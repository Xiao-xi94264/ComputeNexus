package com.computenexus.recommendations;

import com.computenexus.support.AccountSessionFixture;
import com.computenexus.support.RecommendationFixtures;
import com.computenexus.support.RecommendationFixtures.OfferRow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 04 票验收：关键信息缺失时保存追问，接受本人回答后重新判断。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP；身份来自真实注册与登录，
 * 方案、报价与入口状态直接写入迁移后的表。
 *
 * <p>本票确认口径：
 * <ul>
 *   <li>缺租用时长（或预算金额与币种）时保存待补充状态与该项目的追问；待补充不产生推荐结果，
 *       也不展示小时价，因此响应里不存在提前给出的预算符合结论（ADR 0013 的小时价展示留给后续票）；</li>
 *   <li>回答在事务内接受：更新条件、写入回答并重新判断；仍缺关键信息保持待补充并给出下一项追问，
 *       信息足够时复用 02 票的必须条件与预算筛选；</li>
 *   <li>一个追问编号至多保存一次有效回答，重复回答、非法回答、越权与状态冲突都保留原条件与原结果。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClarifyMissingInputTest {

    private static final String REQUESTER_USERNAME = "clarify-requester";

    private static final String OTHER_USERNAME = "clarify-other";

    private static final String PATH = "/api/v1/recommendation-requests";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

    private RecommendationFixtures fixtures;

    @BeforeEach
    void prepareAccounts() throws Exception {
        fixtures = new RecommendationFixtures(jdbcTemplate);
        fixtures.cleanAll();
        accounts = new AccountSessionFixture(port, objectMapper);
        accounts.register(REQUESTER_USERNAME);
        accounts.register(OTHER_USERNAME);
    }

    @AfterEach
    void cleanTables() {
        fixtures.cleanAll();
    }

    @Test
    void missingDurationReturnsPendingInputWithDurationQuestion() throws Exception {
        fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");

        HttpResponse<String> response = post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2},
                 "budgetAmount":250.00,"currency":"CNY"}""", accounts.login(REQUESTER_USERNAME));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(201);
        JsonNode data = dataOf(response);

        // 缺时长：待补充 + 时长追问，且不产生任何推荐结果。
        assertThat(data.path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(data.path("recommendationResults")).isEmpty();
        long requestId = data.path("requestId").asLong();
        assertThat(requestId).isPositive();

        JsonNode clarifications = data.path("clarifications");
        assertThat(clarifications).hasSize(1);
        JsonNode question = clarifications.get(0);
        assertThat(question.path("questionKind").asText()).isEqualTo("RENTAL_DURATION");
        assertThat(question.path("question").asText()).isNotBlank();
        // 尚未回答：回答内容与回答时间都不返回。
        assertThat(question.get("answer")).isNull();
        assertThat(question.get("answeredAt")).isNull();
        assertThat(question.path("recordedAt").asText()).isNotBlank();

        // 待补充不展示小时价，也就不存在提前给出的预算符合结论。
        assertThat(response.body()).doesNotContain("hourlyPrice");
        assertThat(response.body()).doesNotContain("withinBudget");

        // 本人回查：同一条追问与同一份状态。
        HttpResponse<String> readBack = get(PATH + "/" + requestId, accounts.login(REQUESTER_USERNAME));
        assertThat(readBack.statusCode()).as("body=%s", readBack.body()).isEqualTo(200);
        JsonNode readData = objectMapper.readTree(readBack.body()).path("data");
        assertThat(readData.path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(readData.path("clarifications")).hasSize(1);
        assertThat(readData.path("clarifications").get(0).path("questionId").asLong())
                .isEqualTo(question.path("questionId").asLong());

        // 库内：一条未回答的追问，需求保持待补充，推荐结果零写入。
        assertThat(clarificationCount(requestId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT answer_content FROM recommendation_clarification WHERE recommendation_request_id = ?",
                String.class, requestId)).isNull();
        assertThat(requestStatus(requestId)).isEqualTo("PENDING_INPUT");
        assertThat(resultCount(requestId)).isZero();
    }

    @Test
    void durationAnswerRescreensWithSavedConditionsAndBudget() throws Exception {
        OfferRow higherCost = fixtures.insertOffer(2, "11.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");
        // 10.00 CNY/卡时 × 2 卡 × 10 小时 + 固定费用 5.00 + 必收项 5.00 = 210.00。
        OfferRow offer = fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");

        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2},
                 "sortPreferences":[{"type":"LOWEST_TOTAL_COST"}],"budgetAmount":250.00,"currency":"CNY"}""", session));
        long requestId = submitted.path("requestId").asLong();
        long questionId = submitted.path("clarifications").get(0).path("questionId").asLong();
        String conditionsBefore = savedConditions(requestId);

        HttpResponse<String> response = post(PATH + "/" + requestId + "/answers",
                answerBody(questionId, "10"), session);
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        // 回答后重新判断：信息足够，按 02 票的必须条件与预算筛选出候选。
        assertThat(data.path("status").asText()).isEqualTo("MATCHED");
        assertThat(data.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(data.path("recommendationResults")).hasSize(2);
        assertThat(data.path("recommendationResults").get(1).path("offerId").asLong()).isEqualTo(higherCost.id());
        JsonNode result = data.path("recommendationResults").get(0);
        assertThat(result.path("sortBasis").isArray()).isTrue();
        assertThat(result.path("offerId").asLong()).isEqualTo(offer.id());
        assertThat(result.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("210.00");

        // 用户已明确的必须条件与预算原样保留。
        assertThat(data.path("mustSatisfyConditions")).isEqualTo(objectMapper.readTree("{\"gpuCount\":2}"));
        assertThat(data.path("budgetAmount").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(savedConditions(requestId)).isEqualTo(conditionsBefore);
        assertThat(savedBudget(requestId)).isEqualByComparingTo("250.00");

        // 追问与回答：同一条追问已回答，回答内容原样返回。
        JsonNode clarifications = data.path("clarifications");
        assertThat(clarifications).hasSize(1);
        assertThat(clarifications.get(0).path("questionId").asLong()).isEqualTo(questionId);
        assertThat(clarifications.get(0).path("status").asText()).isEqualTo("ANSWERED");
        assertThat(clarifications.get(0).path("answer").decimalValue()).isEqualByComparingTo("10");
        assertThat(clarifications.get(0).path("answeredAt").asText()).isNotBlank();

        // 库内：需求已转为有匹配方案，回答只保存一次，结果按本次筛选写入。
        assertThat(requestStatus(requestId)).isEqualTo("MATCHED");
        assertThat(savedDuration(requestId)).isEqualByComparingTo("10.00");
        assertThat(clarificationStatus(questionId)).isEqualTo("ANSWERED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT answer_content FROM recommendation_clarification WHERE id = ?", String.class, questionId))
                .isEqualTo("10");
        assertThat(resultCount(requestId)).isEqualTo(2);

        // 本人回查：详情可回查追问与回答，以及本次筛选结果。
        JsonNode readData = objectMapper.readTree(get(PATH + "/" + requestId, session).body()).path("data");
        assertThat(readData.path("status").asText()).isEqualTo("MATCHED");
        assertThat(readData.path("clarifications")).hasSize(1);
        assertThat(readData.path("clarifications").get(0).path("answer").decimalValue())
                .isEqualByComparingTo("10");
        assertThat(readData.path("recommendationResults")).isEqualTo(data.path("recommendationResults"));
    }

    @Test
    void answerCanProduceNoMatchWithSavedAlternatives() throws Exception {
        OfferRow offer = fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");
        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2},"budgetAmount":180.00,"currency":"CNY"}
                """, session));
        long requestId = submitted.path("requestId").asLong();
        long questionId = submitted.path("clarifications").get(0).path("questionId").asLong();
        JsonNode answered = dataOf(post(PATH + "/" + requestId + "/answers", answerBody(questionId, "10"), session));
        assertThat(answered.path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(answered.path("clarifications").get(0).path("status").asText()).isEqualTo("ANSWERED");
        assertThat(answered.path("alternatives").get(0).path("offerId").asLong()).isEqualTo(offer.id());
        assertThat(answered.path("noMatchReasons").get(0).path("field").asText()).isEqualTo("budgetAmount");
        assertThat(savedBudget(requestId)).isEqualByComparingTo("180.00");
        JsonNode readBack = dataOf(get(PATH + "/" + requestId, session));
        assertThat(readBack.path("alternatives")).isEqualTo(answered.path("alternatives"));
    }


    @Test
    void answeringDurationWithoutBudgetReturnsNextBudgetQuestion() throws Exception {
        OfferRow offer = fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");

        String session = accounts.login(REQUESTER_USERNAME);
        // 时长与预算都缺：两项追问按「先时长、后预算」保存。
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2}}""", session));
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_INPUT");
        long requestId = submitted.path("requestId").asLong();
        JsonNode askedQuestions = submitted.path("clarifications");
        assertThat(askedQuestions).hasSize(2);
        assertThat(askedQuestions.get(0).path("questionKind").asText()).isEqualTo("RENTAL_DURATION");
        assertThat(askedQuestions.get(1).path("questionKind").asText()).isEqualTo("BUDGET");
        long durationQuestionId = askedQuestions.get(0).path("questionId").asLong();
        long budgetQuestionId = askedQuestions.get(1).path("questionId").asLong();

        // 回答时长：仍缺预算，保持待补充并留下下一项追问，不提前给出结果。
        HttpResponse<String> afterDuration = post(PATH + "/" + requestId + "/answers",
                answerBody(durationQuestionId, "10"), session);
        assertThat(afterDuration.statusCode()).as("body=%s", afterDuration.body()).isEqualTo(200);
        JsonNode pending = dataOf(afterDuration);
        assertThat(pending.path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(pending.path("recommendationResults")).isEmpty();
        assertThat(pending.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("10.00");
        JsonNode pendingQuestions = pending.path("clarifications");
        assertThat(pendingQuestions).hasSize(2);
        assertThat(pendingQuestions.get(0).path("status").asText()).isEqualTo("ANSWERED");
        assertThat(pendingQuestions.get(0).path("answer").decimalValue()).isEqualByComparingTo("10");
        assertThat(pendingQuestions.get(1).path("questionId").asLong()).isEqualTo(budgetQuestionId);
        assertThat(pendingQuestions.get(1).path("status").asText()).isEqualTo("AWAITING_ANSWER");
        assertThat(pendingQuestions.get(1).get("answer")).isNull();

        // 预算仍为空，需求仍待补充，推荐结果零写入。
        assertThat(savedBudget(requestId)).isNull();
        assertThat(requestStatus(requestId)).isEqualTo("PENDING_INPUT");
        assertThat(resultCount(requestId)).isZero();

        // 回答预算：信息足够，按已明确的必须条件与预算筛选。
        HttpResponse<String> afterBudget = post(PATH + "/" + requestId + "/answers",
                answerBody(budgetQuestionId, "{\"amount\":250.00,\"currency\":\"CNY\"}"), session);
        assertThat(afterBudget.statusCode()).as("body=%s", afterBudget.body()).isEqualTo(200);
        JsonNode matched = dataOf(afterBudget);
        assertThat(matched.path("status").asText()).isEqualTo("MATCHED");
        assertThat(matched.path("budgetAmount").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(matched.path("currency").asText()).isEqualTo("CNY");
        assertThat(matched.path("recommendationResults")).hasSize(1);
        assertThat(matched.path("recommendationResults").get(0).path("offerId").asLong())
                .isEqualTo(offer.id());
        assertThat(matched.path("clarifications")).hasSize(2);
        assertThat(matched.path("clarifications").get(0).path("status").asText()).isEqualTo("ANSWERED");
        assertThat(matched.path("clarifications").get(1).path("status").asText()).isEqualTo("ANSWERED");
        assertThat(matched.path("clarifications").get(1).path("answer").path("amount").decimalValue())
                .isEqualByComparingTo("250.00");
        assertThat(savedBudget(requestId)).isEqualByComparingTo("250.00");
        assertThat(requestStatus(requestId)).isEqualTo("MATCHED");
    }

    @Test
    void repeatedAnswerIsRejectedKeepingFirstAnswerAndResults() throws Exception {
        fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");
        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2}}""", session));
        long requestId = submitted.path("requestId").asLong();
        long durationQuestionId = submitted.path("clarifications").get(0).path("questionId").asLong();
        long budgetQuestionId = submitted.path("clarifications").get(1).path("questionId").asLong();

        // 第一次回答有效：回答只能保存一次。
        assertThat(post(PATH + "/" + requestId + "/answers", answerBody(durationQuestionId, "10"), session)
                .statusCode()).isEqualTo(200);
        String answerBefore = savedAnswer(durationQuestionId);

        // 同一追问再回答两次（相同值与不同值）：都按状态冲突拒绝，原回答与原条件不变。
        for (String secondAnswer : new String[]{"10", "8"}) {
            HttpResponse<String> repeated = post(PATH + "/" + requestId + "/answers",
                    answerBody(durationQuestionId, secondAnswer), session);
            assertThat(repeated.statusCode()).as("body=%s", repeated.body()).isEqualTo(409);
            assertThat(codeOf(repeated)).isEqualTo("INVALID_TRANSITION");
        }
        assertThat(savedAnswer(durationQuestionId)).isEqualTo(answerBefore);
        assertThat(savedDuration(requestId)).isEqualByComparingTo("10.00");
        assertThat(clarificationStatus(durationQuestionId)).isEqualTo("ANSWERED");
        assertThat(requestStatus(requestId)).isEqualTo("PENDING_INPUT");

        // 补答预算后转为有匹配方案；此时对已回答的预算追问再回答仍按状态冲突拒绝。
        assertThat(post(PATH + "/" + requestId + "/answers",
                answerBody(budgetQuestionId, "{\"amount\":250.00,\"currency\":\"CNY\"}"), session)
                .statusCode()).isEqualTo(200);
        assertThat(requestStatus(requestId)).isEqualTo("MATCHED");
        long resultsAfterMatch = resultCount(requestId);

        HttpResponse<String> answeredAgain = post(PATH + "/" + requestId + "/answers",
                answerBody(budgetQuestionId, "{\"amount\":300.00,\"currency\":\"CNY\"}"), session);
        assertThat(answeredAgain.statusCode()).as("body=%s", answeredAgain.body()).isEqualTo(409);
        assertThat(codeOf(answeredAgain)).isEqualTo("INVALID_TRANSITION");
        assertThat(savedBudget(requestId)).isEqualByComparingTo("250.00");
        assertThat(resultCount(requestId)).isEqualTo(resultsAfterMatch);
        assertThat(requestStatus(requestId)).isEqualTo("MATCHED");
    }

    @Test
    void invalidAnswersAreRejectedWithoutChangingConditionsOrAnsweringTheQuestion() throws Exception {
        fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");
        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2}}""", session));
        long requestId = submitted.path("requestId").asLong();
        long durationQuestionId = submitted.path("clarifications").get(0).path("questionId").asLong();
        long budgetQuestionId = submitted.path("clarifications").get(1).path("questionId").asLong();
        String answerPath = PATH + "/" + requestId + "/answers";

        // 回答内容与追问类型不匹配：时长要数值，预算要金额与币种的对象。
        String[] invalidDurationAnswers = {"\"ten\"", "0", "-5", "10.005", "null", "{}", "[]"};
        for (String answer : invalidDurationAnswers) {
            assertUnprocessableAnswer(post(answerPath, answerBody(durationQuestionId, answer), session), answer);
            assertUnanswered(requestId, durationQuestionId);
        }

        // 追问编号缺失、非正整数或不属于该选型需求：一律按无效回答拒绝。
        String[] invalidQuestionIds = {"{\"answer\":10}", "{\"questionId\":0,\"answer\":10}",
                "{\"questionId\":-3,\"answer\":10}", "{\"questionId\":999999,\"answer\":10}"};
        for (String body : invalidQuestionIds) {
            assertUnprocessableAnswer(post(answerPath, body, session), body);
            assertUnanswered(requestId, durationQuestionId);
        }

        // 另一个需求的追问编号同样不成立：追问按所属需求校验。
        JsonNode otherRequest = dataOf(post(PATH, """
                {"content":"另一个需求","budgetAmount":250.00,"currency":"CNY"}""", session));
        long otherQuestionId = otherRequest.path("clarifications").get(0).path("questionId").asLong();
        assertUnprocessableAnswer(post(answerPath, answerBody(otherQuestionId, "10"), session),
                "question from another request");
        assertUnanswered(requestId, durationQuestionId);

        // 回答时长后预算追问仍待回答：非法预算回答不消耗该追问。
        assertThat(post(answerPath, answerBody(durationQuestionId, "10"), session).statusCode()).isEqualTo(200);
        String[] invalidBudgetAnswers = {"10", "{\"amount\":250.00}", "{\"currency\":\"CNY\"}",
                "{\"amount\":\"250\",\"currency\":\"CNY\"}", "{\"amount\":0,\"currency\":\"CNY\"}",
                "{\"amount\":250.00,\"currency\":\"  \"}"};
        for (String answer : invalidBudgetAnswers) {
            assertUnprocessableAnswer(post(answerPath, answerBody(budgetQuestionId, answer), session), answer);
            assertThat(clarificationStatus(budgetQuestionId)).isEqualTo("AWAITING_ANSWER");
            assertThat(savedAnswer(budgetQuestionId)).isNull();
            assertThat(savedBudget(requestId)).isNull();
            assertThat(requestStatus(requestId)).isEqualTo("PENDING_INPUT");
            assertThat(resultCount(requestId)).isZero();
        }

        // 同一个追问随后仍可用有效回答完成：非法回答没有把它变成已回答。
        assertThat(post(answerPath, answerBody(budgetQuestionId, "{\"amount\":250.00,\"currency\":\"CNY\"}"),
                session).statusCode()).isEqualTo(200);
        assertThat(requestStatus(requestId)).isEqualTo("MATCHED");
    }

    @Test
    void answeringOthersOrUnknownRequestIsRejectedAndKeepsOriginalState() throws Exception {
        fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(),
                "CONFIRMED_AVAILABLE");
        String requesterSession = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2}}""", requesterSession));
        long requestId = submitted.path("requestId").asLong();
        long durationQuestionId = submitted.path("clarifications").get(0).path("questionId").asLong();

        // 他人回答本人的需求：按不可见处理，原需求、追问与回答都不变。
        HttpResponse<String> otherAccount = post(PATH + "/" + requestId + "/answers",
                answerBody(durationQuestionId, "10"), accounts.login(OTHER_USERNAME));
        assertThat(otherAccount.statusCode()).as("body=%s", otherAccount.body()).isEqualTo(404);
        assertThat(codeOf(otherAccount)).isEqualTo("DEMAND_NOT_FOUND");
        assertUnanswered(requestId, durationQuestionId);

        // 未登录：先按会话拒绝，不读取也不保存任何回答。
        HttpResponse<String> anonymous = post(PATH + "/" + requestId + "/answers",
                answerBody(durationQuestionId, "10"), null);
        assertThat(anonymous.statusCode()).isEqualTo(401);
        assertThat(codeOf(anonymous)).isEqualTo("AUTH_REQUIRED");
        assertUnanswered(requestId, durationQuestionId);

        // 编号不存在或格式非法：与不属于本账号同一口径。
        for (String path : new String[]{PATH + "/999999/answers", PATH + "/abc/answers",
                PATH + "/0/answers"}) {
            HttpResponse<String> unknown = post(path, answerBody(durationQuestionId, "10"), requesterSession);
            assertThat(unknown.statusCode()).as("path=%s body=%s", path, unknown.body()).isEqualTo(404);
            assertThat(codeOf(unknown)).isEqualTo("DEMAND_NOT_FOUND");
            assertUnanswered(requestId, durationQuestionId);
        }
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("body=%s", response.body()).isEqualTo("0");
        return body.path("data");
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }


    @Test
    void concurrentAnswersToDifferentQuestionsKeepBothInputs() throws Exception {
        fixtures.insertOffer(2, "10.00", "5.00", "5.00", "CNY", fixtures.validQuote(), "CONFIRMED_AVAILABLE");
        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode submitted = dataOf(post(PATH, """
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2}}
                """, session));
        long requestId = submitted.path("requestId").asLong();
        long durationQuestion = submitted.path("clarifications").get(0).path("questionId").asLong();
        long budgetQuestion = submitted.path("clarifications").get(1).path("questionId").asLong();
        String answerPath = PATH + "/" + requestId + "/answers";

        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<String>> duration;
            Future<HttpResponse<String>> budget;
            try (Connection connection = jdbcTemplate.getDataSource().getConnection();
                 PreparedStatement lock = connection.prepareStatement(
                         "SELECT id FROM recommendation_request WHERE id = ? FOR UPDATE")) {
                connection.setAutoCommit(false);
                lock.setLong(1, requestId);
                try (ResultSet rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                duration = workers.submit(() -> post(answerPath, answerBody(durationQuestion, "10"), session));
                awaitBlockedAnswers(1);
                budget = workers.submit(() -> post(answerPath,
                        answerBody(budgetQuestion, "{\"amount\":250.00,\"currency\":\"CNY\"}"), session));
                awaitBlockedAnswers(2);
                connection.commit();
            }
            assertThat(duration.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(budget.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        } finally {
            workers.shutdownNow();
        }

        JsonNode readBack = dataOf(get(PATH + "/" + requestId, session));
        assertThat(readBack.path("status").asText()).isEqualTo("MATCHED");
        assertThat(readBack.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(readBack.path("budgetAmount").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(readBack.path("recommendationResults")).hasSize(1);
        assertThat(clarificationStatus(durationQuestion)).isEqualTo("ANSWERED");
        assertThat(clarificationStatus(budgetQuestion)).isEqualTo("ANSWERED");
    }

    private void awaitBlockedAnswers(int count) {
        await().pollInterval(10, TimeUnit.MILLISECONDS).atMost(4, TimeUnit.SECONDS).until(() ->
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
                        Integer.class) == count);
    }


    private String answerBody(long questionId, String answerJson) {
        return "{\"questionId\":" + questionId + ",\"answer\":" + answerJson + "}";
    }

    private String savedConditions(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT must_satisfy_conditions FROM recommendation_request WHERE id = ?", String.class, requestId);
    }

    private BigDecimal savedBudget(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT budget_amount FROM recommendation_request WHERE id = ?", BigDecimal.class,
                requestId);
    }

    private BigDecimal savedDuration(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT rental_duration_hours FROM recommendation_request WHERE id = ?",
                BigDecimal.class, requestId);
    }

    private String clarificationStatus(long questionId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM recommendation_clarification WHERE id = ?", String.class, questionId);
    }

    private String savedAnswer(long questionId) {
        return jdbcTemplate.queryForObject(
                "SELECT answer_content FROM recommendation_clarification WHERE id = ?", String.class, questionId);
    }

    private String codeOf(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body()).path("code").asText();
    }

    /**
     * 非法回答被拒绝后，需求与追问都保持原样：时长未补充、追问仍待回答、状态仍待补充、无结果。
     */
    private void assertUnanswered(long requestId, long questionId) {
        assertThat(clarificationStatus(questionId)).isEqualTo("AWAITING_ANSWER");
        assertThat(savedAnswer(questionId)).isNull();
        assertThat(savedDuration(requestId)).isNull();
        assertThat(requestStatus(requestId)).isEqualTo("PENDING_INPUT");
        assertThat(resultCount(requestId)).isZero();
    }

    private void assertUnprocessableAnswer(HttpResponse<String> response, String label) throws Exception {
        assertThat(response.statusCode()).as("%s -> body=%s", label, response.body()).isEqualTo(422);
        assertThat(codeOf(response)).as("%s -> body=%s", label, response.body()).isEqualTo("INVALID_ANSWER");
    }

    private long clarificationCount(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recommendation_clarification WHERE recommendation_request_id = ?",
                Long.class, requestId);
    }

    private String requestStatus(long requestId) {
        return jdbcTemplate.queryForObject("SELECT status FROM recommendation_request WHERE id = ?",
                String.class, requestId);
    }

    private long resultCount(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recommendation_result WHERE recommendation_request_id = ?",
                Long.class, requestId);
    }
}
