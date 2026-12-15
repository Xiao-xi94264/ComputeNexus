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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 09 票验收：已批准且尚未租借时提交并审批第三方平台、GPU 型号或卡数的方案变更。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移 + 真实登录（复用 {@link AccountSessionFixture}）。
 * 申请由 compute-applications/02 的真实提交入口准备并由 05 的决策入口批准；方案变更经
 * {@code POST /applications/{id}/changes}（{@code changeType=OFFER_CHANGE}）提出、经
 * {@code POST /applications/{id}/changes/{changeId}/decisions} 处理；快照、两级预算与流水直接核对表。
 *
 * <p>业务口径（规格 2.2、第 5 节，经需求方确认）：提交变更立即写入新快照但不动用原快照与原占用，
 * 适用快照 = 最新一版「未被变更引用或其变更已批准」的快照；批准时同一事务切换适用快照，需增额时
 * 按差额校验最新两级余额并占用差额，降价时原占用保留至取消或结算；拒绝或取消后仍用原快照；
 * 变更提交采用可核验的有效报价（口径与初次提交一致）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationOfferChangeTest {

    private static final String OWNER_A_USERNAME = "offer-change-owner-a";

    private static final String MEMBER_A1_USERNAME = "offer-change-member-a1";

    private static final String MEMBER_A2_USERNAME = "offer-change-member-a2";

    private static final String OWNER_B_USERNAME = "offer-change-owner-b";

    private static final String UNJOINED_USERNAME = "offer-change-unjoined";

    private static final String TEAM_A_NAME = "方案变更团队A";

    private static final String TEAM_B_NAME = "方案变更团队B";

    /** 首次申请金额：按原方案 8 卡、24 小时估算（9.50 × 8 × 24 + 50.00 + 20.00）。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    /** 变更后方案的高单价：12.00 × 8 × 24 + 50.00 + 20.00 = 2374.00，需增额 480.00。 */
    private static final String HIGHER_UNIT_PRICE = "12.00";

    private static final String HIGHER_ESTIMATED_TOTAL = "2374.00";

    private static final String HIGHER_DIFFERENCE = "480.00";

    /** 变更后方案的低单价：6.00 × 8 × 24 + 50.00 + 20.00 = 1222.00，低于原批准额度。 */
    private static final String LOWER_UNIT_PRICE = "6.00";

    private static final String LOWER_ESTIMATED_TOTAL = "1222.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final String ORIGINAL_PLATFORM_NAME = "方案变更平台A";

    private static final String ORIGINAL_GPU_MODEL_NAME = "NVIDIA A100 80GB";

    private static final String CHANGED_PLATFORM_NAME = "方案变更平台B";

    private static final String CHANGED_GPU_MODEL_NAME = "NVIDIA H100 80GB";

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

    private Long originalOfferId;

    @BeforeEach
    void prepareAccountsTeamsAndOffers() throws Exception {
        cleanTables();
        sessions = new AccountSessionFixture(port, objectMapper);

        ownerAId = sessions.register(OWNER_A_USERNAME);
        memberA1Id = sessions.register(MEMBER_A1_USERNAME);
        sessions.register(MEMBER_A2_USERNAME);
        Long ownerBId = sessions.register(OWNER_B_USERNAME);
        sessions.register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("方案变更项目A1", teamAId);
        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, accountId(MEMBER_A2_USERNAME));

        // 两级预算默认都足以容纳原批准与增额差额：团队 10000.00、项目 5000.00。
        insertTeamBudget("10000.00");
        insertProjectBudget("5000.00");
        originalOfferId = insertOfferWithQuote(ORIGINAL_PLATFORM_NAME, ORIGINAL_GPU_MODEL_NAME,
                "https://offer-change.example/platform-a", "https://offer-change.example/offer-a",
                "https://vendor.example/offer-change-a100-80gb", "9.50", "CNY", null);
    }

    @AfterEach
    void cleanTables() {
        // 申请变更引用申请与快照，预算流水引用团队、项目与申请，都必须早于被引用表删除。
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
    void submittedOfferChangeKeepsOriginalSnapshotAndOccupation() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertOfferWithQuote(CHANGED_PLATFORM_NAME, CHANGED_GPU_MODEL_NAME,
                "https://offer-change.example/platform-b", "https://offer-change.example/offer-b",
                "https://vendor.example/offer-change-h100-80gb", HIGHER_UNIT_PRICE, "CNY", null);

        HttpResponse<String> submission = post(changesPath(applicationId),
                offerChangeBody(changedOfferId, "原平台缺卡，更换平台与型号"),
                sessions.login(MEMBER_A1_USERNAME));
        assertThat(submission.statusCode()).as("提交方案变更应返回 201").isEqualTo(201);
        JsonNode submitted = dataOf(submission);
        long changeId = submitted.path("changeId").asLong();
        assertThat(changeId).isPositive();
        assertThat(submitted.path("changeType").asText()).isEqualTo("OFFER_CHANGE");
        assertThat(submitted.path("snapshotId").asLong()).as("变更应关联新快照").isPositive();
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_APPROVAL");

        // 详情仍展示原方案快照与原批准额度：变更未获批前不动用。
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(1);
        assertThat(detail.path("snapshot").path("platformName").asText()).isEqualTo(ORIGINAL_PLATFORM_NAME);
        assertThat(detail.path("snapshot").path("gpuModelName").asText()).isEqualTo(ORIGINAL_GPU_MODEL_NAME);
        assertThat(detail.path("snapshot").path("gpuCount").asInt()).isEqualTo(8);
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(detail.path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.path("changes")).hasSize(1);
        assertThat(detail.path("changes").get(0).path("status").asText()).isEqualTo("PENDING_APPROVAL");

        // 库内：两版快照都在，但待审批变更占住名额、不动预算。
        assertThat(countOf("application_snapshot")).isEqualTo(2);
        assertThat(snapshotIdOf(changeId)).isEqualTo(submitted.path("snapshotId").asLong());
        assertThat(pendingMarkerOf(changeId)).isEqualTo(applicationId);
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(1);
    }

    @Test
    void approvedOfferChangeSwitchesSnapshotAndOccupiesDifference() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "更换更高型号需增加额度");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).as("批准方案变更应返回 200").isEqualTo(200);
        JsonNode decided = dataOf(decision);
        assertThat(decided.path("change").path("status").asText()).isEqualTo("APPROVED");
        assertThat(decided.path("approvedAmount").decimalValue()).as("本次批准记增额差额")
                .isEqualByComparingTo(HIGHER_DIFFERENCE);
        JsonNode application = decided.path("application");
        assertThat(application.path("status").asText()).isEqualTo("APPROVED");
        assertThat(application.path("approvedAmount").decimalValue()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);

        // 适用快照在同一事务切换：响应里就是新方案快照。
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(2);
        assertThat(detail.path("snapshot").path("platformName").asText()).isEqualTo(CHANGED_PLATFORM_NAME);
        assertThat(detail.path("snapshot").path("gpuModelName").asText()).isEqualTo(CHANGED_GPU_MODEL_NAME);
        assertThat(detail.path("snapshot").path("offerId").asLong()).isEqualTo(changedOfferId);
        assertThat(detail.path("offerId").asLong()).as("详情的方案编号随适用快照切换").isEqualTo(changedOfferId);
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);

        // 库内：批准额度、申请方案与两级占用同步到变更后的数值。
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);
        assertThat(offerIdOf(applicationId)).isEqualTo(changedOfferId);
        assertThat(changeStatusOf(changeId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);

        // 审批记录 2 行；差额流水两条与本次审批同一操作编号，变动前后只差差额。
        assertThat(countOf("approval_record")).isEqualTo(2);
        assertThat(countOf("budget_transaction")).isEqualTo(4);
        String operationNumber = jdbcTemplate.queryForObject(
                "SELECT operation_no FROM approval_record WHERE application_change_id = ?", String.class, changeId);
        List<Map<String, Object>> changeTransactions = transactionsOfOperation(operationNumber);
        assertThat(changeTransactions).hasSize(2);
        assertThat(changeTransactions).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> transaction : changeTransactions) {
            assertThat(transaction.get("change_type")).isEqualTo("OCCUPY");
            assertThat(transaction.get("compute_application_id")).isEqualTo(applicationId);
            assertThat(new BigDecimal(transaction.get("amount_before").toString()))
                    .isEqualByComparingTo(REQUESTED_AMOUNT);
            assertThat(new BigDecimal(transaction.get("amount_after").toString()))
                    .isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);
        }

        // 预算查询入口：两级额度同步反映增额后的占用。
        JsonNode teamBudget = getData("/api/v1/teams/" + teamAId + "/budget", sessions.login(OWNER_A_USERNAME));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("7626.00");
        JsonNode projectBudget = getData("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id + "/budget",
                sessions.login(OWNER_A_USERNAME));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(HIGHER_ESTIMATED_TOTAL);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("2626.00");
    }

    @Test
    void lowerCostChangeKeepsOriginalOccupationUntilCancellationOrSettlement() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(LOWER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "更换更经济的平台");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).as("批准降价方案变更应返回 200").isEqualTo(200);
        JsonNode decided = dataOf(decision);
        assertThat(decided.path("change").path("status").asText()).isEqualTo("APPROVED");
        assertThat(decided.path("approvedAmount").isMissingNode() || decided.path("approvedAmount").isNull())
                .as("降价变更不产生增额").isTrue();
        assertThat(decided.path("application").path("approvedAmount").decimalValue())
                .isEqualByComparingTo(REQUESTED_AMOUNT);

        // 适用快照切换到新方案，但批准额度与两级占用原样保留至取消或结算。
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(2);
        assertThat(detail.path("snapshot").path("platformName").asText()).isEqualTo(CHANGED_PLATFORM_NAME);
        assertThat(detail.path("snapshot").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(LOWER_ESTIMATED_TOTAL);
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(offerIdOf(applicationId)).isEqualTo(changedOfferId);
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(2);
    }

    @Test
    void insufficientTeamBudgetBlocksApprovalAndKeepsEverything() throws Exception {
        // 团队总额度批准原申请后只剩 106.00，容纳不下 480.00 的增额差额。
        setTeamTotalBudget("2000.00");
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "增额但团队余额不足");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("APPROVE", null), sessions.login(OWNER_A_USERNAME));

        assertError(decision, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(decision)).contains("团队");

        // 变更仍待审批；原批准额度、两级占用、流水与审批记录全部保持原值。
        assertThat(changeStatusOf(changeId)).isEqualTo("PENDING_APPROVAL");
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("application_snapshot")).isEqualTo(2);
    }

    @Test
    void insufficientProjectLimitBlocksApprovalAndKeepsEverything() throws Exception {
        // 团队余额充足，项目上限批准原申请后只剩 106.00，拦截点在项目层。
        setProjectLimit("2000.00");
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "增额但项目额度不足");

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
    void pendingChangeOfAnyTypeBlocksASecondChange() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);

        // 先提出追加预算：方案变更被唯一待审批名额挡住。
        long supplementalChangeId = submitSupplementalChange(applicationId, "先提出追加");
        HttpResponse<String> offerChange = post(changesPath(applicationId),
                offerChangeBody(changedOfferId, "同时提出方案变更"), sessions.login(MEMBER_A1_USERNAME));
        assertError(offerChange, 409, "CHANGE_PENDING");
        assertThat(countOf("application_change")).isEqualTo(1);

        // 追加被拒绝后名额释放，方案变更可提出；此时再提追加被挡。
        assertThat(post(changeDecisionPath(applicationId, supplementalChangeId),
                decisionBody("REJECT", "追加依据不足"), sessions.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);
        long offerChangeId = submitOfferChange(applicationId, changedOfferId, "名额释放后提出变更");
        HttpResponse<String> secondSupplemental = post(changesPath(applicationId),
                supplementalChangeBody("500.00", "再提追加"), sessions.login(MEMBER_A1_USERNAME));
        assertError(secondSupplemental, 409, "CHANGE_PENDING");
        assertThat(countOf("application_change")).isEqualTo(2);
        assertThat(pendingChangeCountOf(applicationId)).isEqualTo(1);
        assertThat(changeStatusOf(offerChangeId)).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void rejectedOfferChangeKeepsOriginalSnapshotOccupationAndReleasesPendingSlot() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "变更被拒");

        HttpResponse<String> decision = post(changeDecisionPath(applicationId, changeId),
                decisionBody("REJECT", "新方案依据不足，按原方案执行"), sessions.login(OWNER_A_USERNAME));
        assertThat(decision.statusCode()).isEqualTo(200);
        assertThat(dataOf(decision).path("change").path("status").asText()).isEqualTo("REJECTED");

        // 拒绝后仍使用原快照，占用与额度不变；待审批名额释放，可再次提出。
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(1);
        assertThat(detail.path("snapshot").path("platformName").asText()).isEqualTo(ORIGINAL_PLATFORM_NAME);
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(pendingMarkerOf(changeId)).isNull();
        assertThat(submitOfferChange(applicationId, changedOfferId, "拒绝后重新提出")).isPositive();
    }

    @Test
    void cancelledOfferChangeKeepsOriginalSnapshotAndOccupation() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "先提出后取消");

        // 待审批变更由提交人本人取消（规格第 4 节）。
        HttpResponse<String> cancellation = post(changeDecisionPath(applicationId, changeId),
                decisionBody("CANCEL", "暂不更换平台"), sessions.login(MEMBER_A1_USERNAME));
        assertThat(cancellation.statusCode()).isEqualTo(200);
        assertThat(dataOf(cancellation).path("change").path("status").asText()).isEqualTo("CANCELLED");

        assertThat(changeStatusOf(changeId)).isEqualTo("CANCELLED");
        assertThat(pendingMarkerOf(changeId)).isNull();
        JsonNode detail = detailData(applicationId, sessions.login(MEMBER_A1_USERNAME));
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(1);
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(2);
    }

    @Test
    void offerChangeSubmissionValidatesStatusQuoteAndInput() throws Exception {
        long pendingApplicationId = submitPendingApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);

        // 待审批的申请没有批准额度可变更：409 INVALID_TRANSITION。
        assertError(post(changesPath(pendingApplicationId), offerChangeBody(changedOfferId, "提前变更"),
                sessions.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");

        long applicationId = approvedApplication();

        // 已登记费用即已租借：待费用确认状态不允许方案变更（追加预算不受影响）。
        HttpResponse<String> expense = post("/api/v1/applications/" + applicationId + "/expense",
                expenseBody(), sessions.login(MEMBER_A1_USERNAME));
        assertThat(expense.statusCode()).as("登记费用夹具应返回 201").isEqualTo(201);
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "租借后变更"),
                sessions.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");

        // 报价与入参校验另用一笔已批准且尚未租借的申请：状态准入先于方案读取（同重提入口顺序）。
        long rentableApplicationId = approvedApplication();

        // 方案编号不存在：404 OFFER_NOT_FOUND（沿用初次提交口径）。
        assertError(post(changesPath(rentableApplicationId), offerChangeBody(99999, "不存在的方案"),
                sessions.login(MEMBER_A1_USERNAME)), 404, "OFFER_NOT_FOUND");

        // 报价已过期：409 QUOTE_UPDATE_REQUIRED。
        long expiredOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY",
                LocalDateTime.now().minusHours(1));
        assertError(post(changesPath(rentableApplicationId), offerChangeBody(expiredOfferId, "过期报价"),
                sessions.login(MEMBER_A1_USERNAME)), 409, "QUOTE_UPDATE_REQUIRED");

        // 历史外币方案不可选，返回 404 OFFER_NOT_FOUND。
        long foreignOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "HKD", null);
        assertError(post(changesPath(rentableApplicationId), offerChangeBody(foreignOfferId, "外币报价"),
                sessions.login(MEMBER_A1_USERNAME)), 404, "OFFER_NOT_FOUND");

        // 方案编号缺失与原因缺失：422 INVALID_INPUT，不落任何记录。
        assertError(post(changesPath(applicationId),
                objectMapper.writeValueAsString(Map.of("changeType", "OFFER_CHANGE",
                        "reason", "缺方案编号")), sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(changesPath(rentableApplicationId), offerChangeBody(changedOfferId, " "),
                sessions.login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");

        assertThat(countOf("application_change")).isZero();
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(approvedAmountOf(rentableApplicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        // 两笔已批准夹具申请各占用 1894.00：失败路径没有新增占用。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("3788.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("3788.00");
    }

    @Test
    void offerChangeEndpointsReuseApplicationAccessGuards() throws Exception {
        long applicationId = approvedApplication();
        long changedOfferId = insertChangedOffer(HIGHER_UNIT_PRICE, "CNY", null);
        long changeId = submitOfferChange(applicationId, changedOfferId, "权限校验用变更");

        // 提交入口：未登录 401；同队其他成员、其他团队负责人与无团队身份按不可见 404；
        // 所属团队负责人可见但不是提交人，按无操作权限 403。
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "越权变更"), null),
                401, "AUTH_REQUIRED");
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "越权变更"),
                sessions.login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "越权变更"),
                sessions.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "越权变更"),
                sessions.login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(changesPath(applicationId), offerChangeBody(changedOfferId, "越权变更"),
                sessions.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 审批入口：未登录 401；申请人本人不是负责人 403；外团队负责人 404。
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null), null),
                401, "AUTH_REQUIRED");
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(MEMBER_A1_USERNAME)), 403, "FORBIDDEN");
        assertError(post(changeDecisionPath(applicationId, changeId), decisionBody("APPROVE", null),
                sessions.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 不存在的变更编号按 404 CHANGE_NOT_FOUND。
        assertError(post(changeDecisionPath(applicationId, changeId + 1000), decisionBody("APPROVE", null),
                sessions.login(OWNER_A_USERNAME)), 404, "CHANGE_NOT_FOUND");

        // 取消限提交人发起：未接手的负责人代取消 403。
        assertError(post(changeDecisionPath(applicationId, changeId),
                decisionBody("CANCEL", "负责人代为取消"), sessions.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 全部失败后变更仍待审批、两级占用与流水保持原值。
        assertThat(changeStatusOf(changeId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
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

    /** 由申请人提出一项方案变更，返回变更编号。 */
    private long submitOfferChange(long applicationId, long offerId, String reason) throws Exception {
        HttpResponse<String> response = post(changesPath(applicationId),
                offerChangeBody(offerId, reason), sessions.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交方案变更应成功返回 201").isEqualTo(201);
        return dataOf(response).path("changeId").asLong();
    }

    /** 由申请人提出一项追加预算，返回变更编号。 */
    private long submitSupplementalChange(long applicationId, String reason) throws Exception {
        HttpResponse<String> response = post(changesPath(applicationId),
                supplementalChangeBody("500.00", reason), sessions.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提出追加应成功返回 201").isEqualTo(201);
        return dataOf(response).path("changeId").asLong();
    }

    /** 写入变更目标方案（平台 B / H100）及其有效报价，可指定币种与到期时间偏移。 */
    private long insertChangedOffer(String unitPrice, String currency, LocalDateTime expiredAt) {
        String variant = currency.toLowerCase() + (expiredAt == null ? "" : "-expired");
        return insertOfferWithQuote(CHANGED_PLATFORM_NAME, CHANGED_GPU_MODEL_NAME,
                "https://offer-change.example/platform-b-" + variant,
                "https://offer-change.example/offer-b-" + variant,
                "https://vendor.example/offer-change-h100-80gb-" + variant,
                unitPrice, currency, expiredAt);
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

    /** 写入一条按卡计费的完整报价方案，到期时间默认留足 7 日余量，避免测试随日期推移失败。 */
    private long insertOfferWithQuote(String platformName, String gpuModelName, String platformSource,
                                      String offerSource, String gpuSource, String unitPrice,
                                      String currency, LocalDateTime expiredAt) {
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES (?, ?, 24, TRUE)
                """, platformName, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES (?, '80GB HBM2e', ?)
                """, gpuModelName, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, ?, 'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource, offerSource + "/order");
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        LocalDateTime verifiedAt = LocalDateTime.now().minusHours(1);
        LocalDateTime expiresAt = expiredAt != null ? expiredAt : LocalDateTime.now().plusDays(7);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR', ?, 50.00, 8.0000, 20.00, ?, ?)
                """, offer, offerSource + "/quote", currency, new BigDecimal(unitPrice),
                Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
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

    private long offerIdOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT offer_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private String changeStatusOf(long changeId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM application_change WHERE id = ?", String.class, changeId);
    }

    private Long snapshotIdOf(long changeId) {
        return jdbcTemplate.queryForObject(
                "SELECT snapshot_id FROM application_change WHERE id = ?", Long.class, changeId);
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
        body.put("offerId", String.valueOf(originalOfferId));
        body.put("requestedAmount", REQUESTED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        return objectMapper.writeValueAsString(body);
    }

    private String offerChangeBody(long offerId, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("changeType", "OFFER_CHANGE");
        body.put("offerId", String.valueOf(offerId));
        body.put("reason", reason);
        return objectMapper.writeValueAsString(body);
    }

    private String supplementalChangeBody(String supplementalAmount, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("changeType", "SUPPLEMENTAL_BUDGET");
        body.put("supplementalAmount", supplementalAmount);
        body.put("reason", reason);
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
        evidences.add(Map.of("evidenceUrl", "https://billing.example/offer-change-09/evidence-1"));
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
