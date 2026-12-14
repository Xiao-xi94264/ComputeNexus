package com.computenexus.applications;

import com.computenexus.support.AccountSessionFixture;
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
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 10 票验收：已批准或待费用确认的申请按追加预算审批增加额度。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移 + 真实登录（复用 {@link AccountSessionFixture}）。
 * 申请由 compute-applications/02 的真实提交入口准备，并由 05 的真实决策入口批准；
 * 追加预算经 {@code POST /applications/{id}/changes} 提出、经
 * {@code POST /applications/{id}/changes/{changeId}/decisions} 处理；两级预算与流水直接核对表。
 *
 * <p>业务口径（规格 2.2、第 5 节，经需求方确认）：批准追加只按追加差额增加批准金额与两级占用，
 * 原占用保持不变；拒绝或取消追加保留原批准额度、原占用与原申请状态；同一申请至多一项待审批
 * 变更，第二项（含并发提交）返回 409 {@code CHANGE_PENDING}；待费用确认的申请在追加被批准后
 * 仍为待费用确认。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationSupplementalBudgetTest {

    private static final String OWNER_A_USERNAME = "supplement-owner-a";

    private static final String MEMBER_A1_USERNAME = "supplement-member-a1";

    private static final String MEMBER_A2_USERNAME = "supplement-member-a2";

    private static final String OWNER_B_USERNAME = "supplement-owner-b";

    private static final String UNJOINED_USERNAME = "supplement-unjoined";

    private static final String TEAM_A_NAME = "追加团队A";

    private static final String TEAM_B_NAME = "追加团队B";

    /** 首次申请金额：与 05 票同一口径，便于逐项对照差额。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    /** 追加金额：批准后总额 2394.00。 */
    private static final String SUPPLEMENT_AMOUNT = "500.00";

    private static final String APPROVED_TOTAL = "2394.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final long CONCURRENT_TIMEOUT_SECONDS = 30;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private AccountSessionFixture sessions;

    private Long ownerAId;

    private Long memberA1Id;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long offerId;

    @BeforeEach
    void prepareAccountsTeamsAndOffer() throws Exception {
        cleanTables();
        sessions = new AccountSessionFixture(port, objectMapper);

        ownerAId = sessions.register(OWNER_A_USERNAME);
        memberA1Id = sessions.register(MEMBER_A1_USERNAME);
        sessions.register(MEMBER_A2_USERNAME);
        Long ownerBId = sessions.register(OWNER_B_USERNAME);
        sessions.register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("追加项目A1", teamAId);
        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, accountId(MEMBER_A2_USERNAME));

        // 两级预算默认都足以容纳首次申请与追加：团队 10000.00、项目 5000.00。
        insertTeamBudget("10000.00");
        insertProjectBudget("5000.00");
        offerId = insertOfferWithQuote();
    }

    @AfterEach
    void cleanTables() {
        // 申请变更引用申请与快照，预算流水引用团队、项目与申请，费用登记引用申请，
        // 都必须早于被引用表删除。
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM approval_record");
        jdbcTemplate.update("DELETE FROM application_change");
        jdbcTemplate.update("DELETE FROM expense_evidence");
        jdbcTemplate.update("DELETE FROM expense_item");
        jdbcTemplate.update("DELETE FROM expense");
        jdbcTemplate.update("DELETE FROM application_snapshot");
        jdbcTemplate.update("DELETE FROM compute_application");
        jdbcTemplate.update("DELETE FROM project_budget");
        jdbcTemplate.update("DELETE FROM team_budget");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
    }

    @Test
    void approvedSupplementIncreasesOnlyTheDifferenceOnBothBudgets() throws Exception {
        long applicationId = approvedApplication();

        // 提出追加：201，返回变更编号与待审批状态。
        HttpResponse<String> submission = post(changesPath(applicationId),
                changeBody(SUPPLEMENT_AMOUNT, "实际租期延长，费用超出原批准额度"),
                sessions.login(MEMBER_A1_USERNAME));
        assertThat(submission.statusCode()).as("提出追加应返回 201").isEqualTo(201);
        JsonNode submitted = dataOf(submission);
        long changeId = submitted.path("changeId").asLong();
        assertThat(changeId).isPositive();
        assertThat(submitted.path("changeType").asText()).isEqualTo("SUPPLEMENTAL_BUDGET");
        assertThat(submitted.path("supplementalAmount").decimalValue()).isEqualByComparingTo(SUPPLEMENT_AMOUNT);
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_APPROVAL");

        // 审批通过：200，本次批准金额为追加差额，申请批准额度累加。
        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).as("批准追加应返回 200").isEqualTo(200);
        JsonNode decided = dataOf(decision);
        assertThat(decided.path("approvedAmount").decimalValue()).isEqualByComparingTo(SUPPLEMENT_AMOUNT);
        assertThat(decided.path("change").path("changeId").asLong()).isEqualTo(changeId);
        assertThat(decided.path("change").path("status").asText()).isEqualTo("APPROVED");
        JsonNode application = decided.path("application");
        assertThat(application.path("status").asText()).isEqualTo("APPROVED");
        assertThat(application.path("approvedAmount").decimalValue()).isEqualByComparingTo(APPROVED_TOTAL);

        // 审批记录：本次动作属于该变更，批准金额记本次差额，审批人为负责人且非自审。
        JsonNode record = decided.path("approvalRecord");
        assertThat(record.path("applicationChangeId").asLong()).isEqualTo(changeId);
        assertThat(record.path("action").asText()).isEqualTo("APPROVE");
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(record.path("approvedAmount").decimalValue()).isEqualByComparingTo(SUPPLEMENT_AMOUNT);
        assertThat(record.path("ownerSelfReview").asBoolean()).isFalse();
        String operationNumber = record.path("operationNumber").asText();
        assertThat(operationNumber).isNotBlank();

        // 数据库：申请只增加差额，状态不变；变更已批准且不再占用待审批名额。
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(changeStatusOf(changeId)).isEqualTo("APPROVED");
        assertThat(pendingMarkerOf(changeId)).isNull();

        // 两级占用只增加差额：团队与项目各在 1894.00 之上加 500.00。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);

        // 审批记录两行；追加的两条流水与本次审批同一操作编号，且与首次批准的操作编号不同。
        assertThat(countOf("approval_record")).isEqualTo(2);
        assertThat(countOf("budget_transaction")).isEqualTo(4);
        List<Map<String, Object>> supplementTransactions = transactionsOfOperation(operationNumber);
        assertThat(supplementTransactions).hasSize(2);
        assertThat(supplementTransactions).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> transaction : supplementTransactions) {
            assertThat(transaction.get("change_type")).isEqualTo("OCCUPY");
            assertThat(transaction.get("compute_application_id")).isEqualTo(applicationId);
            assertThat(transaction.get("team_id")).isEqualTo(teamAId);
            assertThat(transaction.get("project_id")).isEqualTo(projectA1Id);
            assertThat(new BigDecimal(transaction.get("amount_before").toString()))
                    .isEqualByComparingTo(REQUESTED_AMOUNT);
            assertThat(new BigDecimal(transaction.get("amount_after").toString()))
                    .isEqualByComparingTo(APPROVED_TOTAL);
        }
        String firstOperationNumber = jdbcTemplate.queryForObject(
                "SELECT operation_no FROM approval_record WHERE application_id = ? AND application_change_id IS NULL",
                String.class, applicationId);
        assertThat(firstOperationNumber).isNotEqualTo(operationNumber);

        // 预算查询入口：两级额度同步反映追加后的占用。
        JsonNode teamBudget = getData("/api/v1/teams/" + teamAId + "/budget", sessions.login(OWNER_A_USERNAME));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("7606.00");
        JsonNode projectBudget = getData("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id + "/budget",
                sessions.login(OWNER_A_USERNAME));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("2606.00");

        // 详情接口：批准额度与申请变更状态可回查。
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(detail.path("changes")).hasSize(1);
        assertThat(detail.path("changes").get(0).path("changeId").asLong()).isEqualTo(changeId);
        assertThat(detail.path("changes").get(0).path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.path("approvalRecords")).hasSize(2);
    }

    @Test
    void approvedSupplementKeepsPendingExpenseConfirmationStatus() throws Exception {
        long applicationId = approvedApplication();
        // 先用费用登记把申请推进到待费用确认（expense-reporting/02 的真实入口）。
        HttpResponse<String> expense = post("/api/v1/applications/" + applicationId + "/expense",
                expenseBody(), sessions.login(MEMBER_A1_USERNAME));
        assertThat(expense.statusCode()).as("登记费用应返回 201").isEqualTo(201);
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");

        long changeId = submitChange(applicationId, "费用登记后仍需追加额度");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).isEqualTo(200);

        // 追加批准不改变申请状态：仍待费用确认，只增加批准金额与两级占用。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(dataOf(decision).path("application").path("status").asText())
                .isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(changeStatusOf(changeId)).isEqualTo("APPROVED");
    }

    @Test
    void teamBudgetShortfallRejectsSupplementAndLeavesEverythingUntouched() throws Exception {
        // 团队额度只够首次申请：2000.00 批准 1894.00 后可用 106.00，容纳不下 500.00。
        setTeamTotalBudget("2000.00");
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "租期延长需要追加");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));

        assertError(decision, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(decision)).contains("团队");

        // 变更仍待审批，可再次被处理；原批准额度、两级占用与流水保持原值。
        assertThat(changeStatusOf(changeId)).isEqualTo("PENDING_APPROVAL");
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(1);
    }

    @Test
    void projectLimitShortfallRejectsSupplementAndLeavesEverythingUntouched() throws Exception {
        // 团队额度充足，项目上限只够首次申请：2000.00 批准 1894.00 后剩余 106.00。
        setProjectLimit("2000.00");
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "租期延长需要追加");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));

        assertError(decision, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(decision)).contains("项目");

        assertThat(changeStatusOf(changeId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(1);
    }

    @Test
    void rejectedSupplementKeepsOriginalApprovalAndOccupation() throws Exception {
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "租期延长需要追加");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("REJECT", "追加依据不足，按原额度执行"), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).isEqualTo(200);
        JsonNode decided = dataOf(decision);
        assertThat(decided.path("change").path("status").asText()).isEqualTo("REJECTED");
        assertThat(decided.path("approvedAmount").isMissingNode() || decided.path("approvedAmount").isNull())
                .as("拒绝追加不产生批准金额").isTrue();
        assertThat(decided.path("application").path("status").asText()).isEqualTo("APPROVED");
        assertThat(decided.path("application").path("approvedAmount").decimalValue())
                .isEqualByComparingTo(REQUESTED_AMOUNT);

        // 库内：申请状态、批准额度、两级占用与流水都不变；变更记录与审批记录各留一行。
        assertThat(changeStatusOf(changeId)).isEqualTo("REJECTED");
        assertThat(pendingMarkerOf(changeId)).isNull();
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(2);
        Map<String, Object> changeRecord = jdbcTemplate.queryForMap(
                "SELECT action, reason, approved_amount, application_change_id FROM approval_record "
                        + "WHERE application_change_id = ?", changeId);
        assertThat(changeRecord.get("action")).isEqualTo("REJECT");
        assertThat(changeRecord.get("reason")).isEqualTo("追加依据不足，按原额度执行");
        assertThat(changeRecord.get("approved_amount")).isNull();
    }

    @Test
    void cancelledSupplementKeepsOriginalApprovalAndOccupation() throws Exception {
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "暂不需要追加，先提出后取消");

        // 待审批变更由本人取消（规格第 4 节「取消待审批的申请变更由本人或接手的负责人发起」）。
        HttpResponse<String> cancellation = post(changeDecisionPath(applicationId, changeId),
                decisionBody("CANCEL", "费用已按原额度结算，撤回追加"), sessions.login(MEMBER_A1_USERNAME));
        assertThat(cancellation.statusCode()).isEqualTo(200);
        assertThat(dataOf(cancellation).path("change").path("status").asText()).isEqualTo("CANCELLED");

        assertThat(changeStatusOf(changeId)).isEqualTo("CANCELLED");
        assertThat(pendingMarkerOf(changeId)).isNull();
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(2);
    }

    @Test
    void secondPendingChangeIsRefusedAndReopensAfterTheFirstIsClosed() throws Exception {
        long applicationId = approvedApplication();
        long firstChangeId = submitChange(applicationId, "第一次追加申请");

        // 同一申请至多一项待审批变更：第二项 409 CHANGE_PENDING，库内只留一行。
        HttpResponse<String> second = post(changesPath(applicationId),
                changeBody(SUPPLEMENT_AMOUNT, "第二次追加申请"), sessions.login(MEMBER_A1_USERNAME));
        assertError(second, 409, "CHANGE_PENDING");
        assertThat(countOf("application_change")).isEqualTo(1);

        // 第一项被拒绝后重新可提：待审批名额随状态释放。
        assertThat(post(changeDecisionPath(applicationId, firstChangeId),
                decisionBody("REJECT", "追加依据不足"), sessions.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);
        HttpResponse<String> third = post(changesPath(applicationId),
                changeBody(SUPPLEMENT_AMOUNT, "补充凭证后重新申请"), sessions.login(MEMBER_A1_USERNAME));
        assertThat(third.statusCode()).as("待审批名额释放后可再次提出").isEqualTo(201);
        assertThat(countOf("application_change")).isEqualTo(2);
        assertThat(pendingChangeCountOf(applicationId)).isEqualTo(1);
    }

    @Test
    void concurrentChangeSubmissionsAcceptOnlyOne() throws Exception {
        long applicationId = approvedApplication();
        String memberSession = sessions.login(MEMBER_A1_USERNAME);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier startLine = new CyclicBarrier(2);
        try {
            Future<HttpResponse<String>> first = executor.submit(
                    () -> submitChangeAfterStartLine(startLine, applicationId, "并发追加一", memberSession));
            Future<HttpResponse<String>> second = executor.submit(
                    () -> submitChangeAfterStartLine(startLine, applicationId, "并发追加二", memberSession));

            List<HttpResponse<String>> responses = List.of(
                    first.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    second.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS));

            // 恰好一项成功，另一项按待审批名额被拒；不预设谁成功。
            assertThat(responses).extracting(HttpResponse::statusCode)
                    .containsExactlyInAnyOrder(201, 409);
            HttpResponse<String> rejected = responses.stream()
                    .filter(response -> response.statusCode() == 409)
                    .findFirst()
                    .orElseThrow();
            assertThat(objectMapper.readTree(rejected.body()).path("code").asText()).isEqualTo("CHANGE_PENDING");
        } finally {
            executor.shutdownNow();
        }

        // 库内只落一项待审批变更。
        assertThat(countOf("application_change")).isEqualTo(1);
        assertThat(pendingChangeCountOf(applicationId)).isEqualTo(1);
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
    }

    @Test
    void changeSubmissionRequiresApprovedApplicationAndValidInput() throws Exception {
        long pendingApplicationId = submitPendingApplication();

        // 待审批的申请没有批准额度可供追加：409 INVALID_TRANSITION，不产生变更记录。
        assertError(post(changesPath(pendingApplicationId), changeBody(SUPPLEMENT_AMOUNT, "提前追加"),
                sessions.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(countOf("application_change")).isZero();

        long applicationId = approvedApplication();

        // 金额缺失、为零、超过两位小数与未知变动类型都按 422 拒绝，且不落记录。
        assertError(post(changesPath(applicationId), changeBody(null, "缺金额"),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId), changeBody("0.00", "零追加"),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId), changeBody("-100.00", "负数追加"),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId), changeBody("500.005", "三位小数"),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, " "),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId),
                objectMapper.writeValueAsString(Map.of("changeType", "OFFER_CHANGE",
                        "reason", "更换卡数")), sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "超".repeat(501)),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertThat(countOf("application_change")).isZero();
    }

    @Test
    void changeEndpointsReuseApplicationAccessGuards() throws Exception {
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "权限校验用追加");

        // 未登录 401；同团队其他成员不在查看范围、其他团队负责人与无团队身份都按不可见 404；
        // 所属团队负责人可见但不是提交人，按无操作权限 403。
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "越权追加"), null),
                401, "AUTH_REQUIRED");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "越权追加"),
                sessions.login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "越权追加"),
                sessions.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "越权追加"),
                sessions.login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, "越权追加"),
                sessions.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 审批入口：未登录 401；申请人本人不是负责人 403；外团队负责人 404。
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null), null),
                401, "AUTH_REQUIRED");
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(MEMBER_A1_USERNAME)), 403, "FORBIDDEN");
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 不存在的变更编号按 404 CHANGE_NOT_FOUND，且不透露其他申请的变更。
        assertError(post(changeDecisionPath(applicationId, changeId + 1000), decisionBody("APPROVE", null),
                sessions.login(OWNER_A_USERNAME)), 404, "CHANGE_NOT_FOUND");

        // 取消限提交人发起（规格第 4 节「由本人或接手的负责人发起」）：未接手的负责人只批准或拒绝。
        assertError(post(changeDecisionPath(applicationId, changeId),
                decisionBody("CANCEL", "负责人代为取消"), sessions.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 超过审批记录列宽的原因按输入不合法拒绝，不落库。
        assertError(post(changeDecisionPath(applicationId, changeId),
                decisionBody("REJECT", "超".repeat(501)), sessions.login(OWNER_A_USERNAME)), 422, "INVALID_INPUT");

        // 全部失败后变更仍待审批、两级占用与流水保持原值。
        assertThat(changeStatusOf(changeId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
    }

    @Test
    void repeatedSupplementDecisionIsRefusedWithoutDoubleOccupation() throws Exception {
        long applicationId = approvedApplication();
        long changeId = submitChange(applicationId, "租期延长需要追加");

        assertThat(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(OWNER_A_USERNAME)).statusCode()).isEqualTo(200);

        // 已批准的变更不能再次批准，也不能被拒绝：409 INVALID_TRANSITION，占用不重复增加。
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("REJECT", "重复处理"),
                sessions.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");

        assertThat(changeStatusOf(changeId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_TOTAL);
        assertThat(countOf("budget_transaction")).isEqualTo(4);
        assertThat(countOf("approval_record")).isEqualTo(2);
    }

    // ---- 夹具 ----

    /** 用 02 的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication() throws Exception {
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/applications",
                submissionBody(), sessions.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 准备一笔已批准申请：真实提交后由负责人按申请金额批准。 */
    private long approvedApplication() throws Exception {
        long applicationId = submitPendingApplication();
        HttpResponse<String> approval = post("/api/v1/applications/" + applicationId + "/decisions",
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));
        assertThat(approval.statusCode()).as("批准夹具应成功返回 200").isEqualTo(200);
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        return applicationId;
    }

    /** 由申请人提出一项追加预算，返回变更编号。 */
    private long submitChange(long applicationId, String reason) throws Exception {
        HttpResponse<String> response = post(changesPath(applicationId),
                changeBody(SUPPLEMENT_AMOUNT, reason), sessions.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提出追加应成功返回 201").isEqualTo(201);
        return dataOf(response).path("changeId").asLong();
    }

    private HttpResponse<String> submitChangeAfterStartLine(CyclicBarrier startLine, long applicationId,
                                                            String reason, String sessionId) throws Exception {
        startLine.await(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return post(changesPath(applicationId), changeBody(SUPPLEMENT_AMOUNT, reason), sessionId);
    }

    private void insertTeamBudget(String totalBudget) {
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', ?)
                """, teamAId, new BigDecimal(totalBudget));
    }

    private void insertProjectBudget(String projectLimit) {
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, ?)
                """, teamAId, projectA1Id, new BigDecimal(projectLimit));
    }

    private void setTeamTotalBudget(String totalBudget) {
        jdbcTemplate.update("UPDATE team_budget SET total_budget = ? WHERE team_id = ?",
                new BigDecimal(totalBudget), teamAId);
    }

    private void setProjectLimit(String projectLimit) {
        jdbcTemplate.update("UPDATE project_budget SET project_limit = ? WHERE team_id = ? AND project_id = ?",
                new BigDecimal(projectLimit), teamAId, projectA1Id);
    }

    private long newTeam(String name, Long ownerAccountId) {
        jdbcTemplate.update("INSERT INTO team (name, owner_account_id) VALUES (?, ?)", name, ownerAccountId);
        return jdbcTemplate.queryForObject("SELECT id FROM team WHERE name = ?", Long.class, name);
    }

    private long newProject(String name, Long teamId) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, teamId);
        return jdbcTemplate.queryForObject("SELECT id FROM project WHERE name = ?", Long.class, name);
    }

    private void insertMembership(Long teamId, Long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    /** 写入一条按卡计费的完整有效报价，到期时间留足余量，避免测试随日期推移失败。 */
    private long insertOfferWithQuote() {
        String platformSource = "https://supplement-platform.example/quote-source";
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('追加平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/supplement-a100-80gb";
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://supplement-platform.example/a100-8";
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://supplement-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        LocalDateTime verifiedAt = LocalDateTime.now().minusHours(1);
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(7);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, 'CNY', 'PER_GPU_HOUR', 9.50, 50.00, 8.0000, 20.00, ?, ?)
                """, offer, offerSource + "/quote", Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
    }

    // ---- 数据库核对 ----

    private String statusOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM compute_application WHERE id = ?", String.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private String changeStatusOf(long changeId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM application_change WHERE id = ?", String.class, changeId);
    }

    private Long pendingMarkerOf(long changeId) {
        return jdbcTemplate.queryForObject(
                "SELECT pending_application_id FROM application_change WHERE id = ?", Long.class, changeId);
    }

    private long pendingChangeCountOf(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM application_change WHERE application_id = ? AND status = 'PENDING_APPROVAL'",
                Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private BigDecimal teamOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamAId);
    }

    private BigDecimal projectOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamAId, projectA1Id);
    }

    private List<Map<String, Object>> transactionsOfOperation(String operationNumber) {
        return jdbcTemplate.queryForList("""
                SELECT operation_no, team_id, project_id, compute_application_id, budget_object,
                       change_type, amount_before, amount_after, recorded_at
                FROM budget_transaction
                WHERE operation_no = ?
                """, operationNumber);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String changesPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/changes";
    }

    private String changeDecisionPath(long applicationId, long changeId) {
        return changesPath(applicationId) + "/" + changeId + "/decisions";
    }

    private String submissionBody() throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectA1Id));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", REQUESTED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        return objectMapper.writeValueAsString(body);
    }

    private String changeBody(String supplementalAmount, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("changeType", "SUPPLEMENTAL_BUDGET");
        if (supplementalAmount != null) {
            body.put("supplementalAmount", supplementalAmount);
        }
        if (reason != null) {
            body.put("reason", reason);
        }
        return objectMapper.writeValueAsString(body);
    }

    private String decisionBody(String action, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        if (action != null) {
            body.put("action", action);
        }
        if (reason != null) {
            body.put("reason", reason);
        }
        return objectMapper.writeValueAsString(body);
    }

    private String expenseBody() throws Exception {
        List<Map<String, String>> items = new ArrayList<>();
        items.add(Map.of("name", "算力费用", "amount", "1180.00"));
        items.add(Map.of("name", "存储费用", "amount", "120.00"));
        List<Map<String, String>> evidences = new ArrayList<>();
        evidences.add(Map.of("evidenceUrl", "https://billing.example/supplement-10/evidence-1"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("evidences", evidences);
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode detailData(long applicationId, String sessionId) throws Exception {
        HttpResponse<String> response = get("/api/v1/applications/" + applicationId, sessionId);
        assertThat(response.statusCode()).as("申请详情应成功").isEqualTo(200);
        return dataOf(response);
    }

    private JsonNode getData(String path, String sessionId) throws Exception {
        HttpResponse<String> response = get(path, sessionId);
        assertThat(response.statusCode()).as("查询 %s 应成功", path).isEqualTo(200);
        return dataOf(response);
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(sessions.url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(sessions.url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("响应应为成功码，实际响应：%s", response.body()).isEqualTo("0");
        return body.path("data");
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private String messageOf(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body()).path("message").asText();
    }
}
