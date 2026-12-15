package com.computenexus.applications;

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
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 04 票验收：退回待审批申请，并由原申请人用原编号重提。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录；申请按 02 票的真实
 * HTTP 提交入口准备为待审批，退回走 03 票的真实决策入口，重提走本票的真实 PUT 入口。
 * 申请编号、快照版本、退回记录与两级预算占用直接核对迁移后的表；越权、非法状态、
 * 报价到期与非法入参被拒后核对零新增快照、状态与预算无部分更新。
 *
 * <p>报价时间由运行时刻派生，避免固定到期时间在票面完成后失效（见本票 Answer 的夹具说明）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationReturnAndResubmitTest {

    private static final String PASSWORD = "ApplicationReturn!2026";

    private static final String OWNER_A_USERNAME = "return-owner-a";

    private static final String MEMBER_A1_USERNAME = "return-member-a1";

    private static final String MEMBER_A2_USERNAME = "return-member-a2";

    private static final String OWNER_B_USERNAME = "return-owner-b";

    private static final String UNJOINED_USERNAME = "return-unjoined";

    private static final String TEAM_A_NAME = "退回团队A";

    private static final String TEAM_B_NAME = "退回团队B";

    /** 退回原因：退回记录与详情接口按它核对。 */
    private static final String RETURN_REASON = "卡数与项目需求不符，请改回 4 卡方案后重提";

    /** 报价核验时间：按运行时刻派生，保证任意运行日都能作为有效报价使用。 */
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.now().minusDays(1).withNano(0);

    /** 报价到期时间：晚于测试运行时刻，保证提交与重提时报价有效。 */
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.now().plusDays(7).withNano(0);

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerAId;

    private Long memberA1Id;

    private Long memberA2Id;

    private Long ownerBId;

    private Long teamAId;

    private Long projectA1Id;

    /** 提交时的方案：8 卡，按卡计费 9.50。 */
    private Long originalOfferId;

    /** 重提时改用的方案：4 卡，按卡计费 12.00，与首版快照形成可核对差异。 */
    private Long revisedOfferId;

    /** 报价已过期的方案。 */
    private Long expiredOfferId;

    /** 报价币种与团队固定币种不一致的方案。 */
    private Long nonCnyOfferId;

    /** 同批夹具内已生成的方案数，用于来源链接唯一后缀。 */
    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsAndOffers() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        memberA2Id = register(MEMBER_A2_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("退回项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, memberA2Id);

        // 两级预算：团队与项目占用都从零开始，退回与重提都必须保持原值。
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamAId);
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, 5000.00)
                """, teamAId, projectA1Id);

        originalOfferId = insertOffer("退回平台一", 8, new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY", VERIFIED_AT, EXPIRES_AT);
        revisedOfferId = insertOffer("退回平台二", 4, new BigDecimal("12.00"), new BigDecimal("30.00"),
                new BigDecimal("10.00"), "CNY", VERIFIED_AT, EXPIRES_AT);
        expiredOfferId = insertOffer("退回平台三", 8, new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY", VERIFIED_AT.minusDays(30), VERIFIED_AT.minusDays(20));
        nonCnyOfferId = insertOffer("退回平台四", 8, new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "HKD", VERIFIED_AT, EXPIRES_AT);
    }

    @AfterEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM approval_record");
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
    void teamOwnerReturnThenApplicantResubmitsUnderOriginalNumberWithNewSnapshot() throws Exception {
        long applicationId = submitPendingApplication();
        Timestamp recordedAtBefore = recordedAtOf(applicationId);
        BigDecimal teamOccupiedBefore = teamOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectOccupiedBudget();

        // 退回：所属团队负责人把待审批申请转为待修改，审批记录保留原因。
        HttpResponse<String> returned = post(decisionPath(applicationId),
                decisionBody("RETURN", RETURN_REASON), login(OWNER_A_USERNAME));
        assertThat(returned.statusCode()).as("退回应成功返回 200").isEqualTo(200);
        JsonNode returnedData = dataOf(returned);
        assertThat(returnedData.path("application").path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(returnedData.path("application").path("status").asText()).isEqualTo("PENDING_REVISION");
        assertThat(returnedData.path("application").path("approvedAmount").isMissingNode()).isTrue();
        JsonNode returnRecord = returnedData.path("approvalRecord");
        assertThat(returnRecord.path("action").asText()).isEqualTo("RETURN");
        assertThat(returnRecord.path("reason").asText()).isEqualTo(RETURN_REASON);
        assertThat(returnRecord.path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(returnRecord.path("operationNumber").asText()).isNotBlank();
        assertThat(returnRecord.path("approvedAmount").isMissingNode()).isTrue();

        // 退回后：状态待修改，首版快照与审批记录各一份，两级预算占用保持原值。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
        assertThat(snapshotCount(applicationId)).isEqualTo(1);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(recordColumn(applicationId, "action")).isEqualTo("RETURN");
        assertThat(recordColumn(applicationId, "reason")).isEqualTo(RETURN_REASON);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(teamOccupiedBefore);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(projectOccupiedBefore);

        // 重提：原申请人用更新后的方案、租用时长与申请金额重提原申请。
        HttpResponse<String> resubmitted = put(resubmissionPath(applicationId),
                resubmissionBody(revisedOfferId, "2000.00", "20"), login(MEMBER_A1_USERNAME));
        assertThat(resubmitted.statusCode()).as("原申请人重提应成功返回 200").isEqualTo(200);
        JsonNode resubmittedData = dataOf(resubmitted);

        // 响应：沿用原申请编号，状态回到待审批，快照为下一版，退回记录仍在。
        assertThat(resubmittedData.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(resubmittedData.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(resubmittedData.path("offerId").asLong()).isEqualTo(revisedOfferId);
        assertThat(resubmittedData.path("requestedAmount").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(resubmittedData.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("20");
        assertThat(resubmittedData.path("currency").asText()).isEqualTo("CNY");
        assertThat(resubmittedData.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(resubmittedData.path("approvedAmount").isMissingNode()).isTrue();
        JsonNode newSnapshot = resubmittedData.path("snapshot");
        assertThat(newSnapshot.path("revision").asInt()).as("重提追加下一版快照").isEqualTo(2);
        assertThat(newSnapshot.path("offerId").asLong()).isEqualTo(revisedOfferId);
        assertThat(newSnapshot.path("platformName").asText()).isEqualTo("退回平台二");
        assertThat(newSnapshot.path("gpuCount").asInt()).isEqualTo(4);
        assertThat(newSnapshot.path("unitPrice").decimalValue()).isEqualByComparingTo("12.00");
        assertThat(newSnapshot.path("requestedAmount").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(newSnapshot.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("20");
        // 12.00 × 4 × 20 + 固定 30.00 + 必收 10.00 = 1000.00
        assertThat(newSnapshot.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(resubmittedData.path("approvalRecords")).hasSize(1);
        assertThat(resubmittedData.path("approvalRecords").get(0).path("action").asText())
                .as("退回记录随重提保留").isEqualTo("RETURN");
        assertThat(resubmittedData.path("approvalRecords").get(0).path("reason").asText())
                .isEqualTo(RETURN_REASON);

        // 数据库：申请仍是一行、编号与记录时间不变，币种与申请人不被重提改写。
        assertThat(countOf("compute_application")).isEqualTo(1);
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(offerIdOf(applicationId)).isEqualTo(revisedOfferId);
        assertThat(requestedAmountOf(applicationId)).isEqualByComparingTo("2000.00");
        assertThat(rentalDurationOf(applicationId)).isEqualByComparingTo("20");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(applicantOf(applicationId)).isEqualTo(memberA1Id);
        assertThat(recordedAtOf(applicationId)).isEqualTo(recordedAtBefore);

        // 数据库：两版快照并存，首版逐列保留原值，新版按重提当时的值落库。
        assertThat(snapshotCount(applicationId)).isEqualTo(2);
        assertThat(snapshotColumn(applicationId, 1, "offer_id")).isEqualTo(String.valueOf(originalOfferId));
        assertThat(snapshotColumn(applicationId, 1, "platform_name")).isEqualTo("退回平台一");
        assertThat(snapshotColumn(applicationId, 1, "gpu_count")).isEqualTo("8");
        assertThat(snapshotColumn(applicationId, 1, "unit_price")).isEqualTo("9.50");
        assertThat(snapshotColumn(applicationId, 1, "requested_amount")).isEqualTo("1894.00");
        assertThat(snapshotVerifiedAt(applicationId, 1))
                .isEqualTo(Timestamp.valueOf(VERIFIED_AT).toInstant());
        assertThat(snapshotColumn(applicationId, 2, "offer_id")).isEqualTo(String.valueOf(revisedOfferId));
        assertThat(snapshotColumn(applicationId, 2, "platform_name")).isEqualTo("退回平台二");
        assertThat(snapshotColumn(applicationId, 2, "gpu_count")).isEqualTo("4");
        assertThat(snapshotColumn(applicationId, 2, "requested_amount")).isEqualTo("2000.00");
        assertThat(snapshotColumn(applicationId, 2, "estimated_total_cost")).isEqualTo("1000.00");

        // 两级预算占用：退回与重提都不占用也不释放（提交与重提均不占用预算）。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(teamOccupiedBefore);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(projectOccupiedBefore);
        // 退回记录仍是一行，未被重提覆盖或追加。
        assertThat(countOf("approval_record")).isEqualTo(1);

        // 详情：申请人读到待审批、新版快照与保留的退回记录。
        JsonNode detail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(detail.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(2);
        assertThat(detail.path("snapshot").path("platformName").asText()).isEqualTo("退回平台二");
        assertThat(detail.path("approvalRecords")).hasSize(1);
        assertThat(detail.path("approvalRecords").get(0).path("reason").asText()).isEqualTo(RETURN_REASON);

        HttpResponse<String> approved = post(decisionPath(applicationId),
                decisionBody("APPROVE", null), login(OWNER_A_USERNAME));
        assertThat(approved.statusCode()).isEqualTo(200);
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo("2000.00");
        assertThat(teamOccupiedBudget().subtract(teamOccupiedBefore)).isEqualByComparingTo("2000.00");
        assertThat(projectOccupiedBudget().subtract(projectOccupiedBefore)).isEqualByComparingTo("2000.00");
        assertThat(snapshotCount(applicationId)).isEqualTo(2);
        assertThat(countOf("approval_record")).isEqualTo(2);
    }

    @Test
    void resubmissionRejectsOtherAccountsInvalidStateAndExpiredQuoteWithoutPartialWrite() throws Exception {
        long applicationId = submitPendingApplication();

        // 待审批不是可重提状态：先确认非法状态被拒，再由负责人退回，进入待修改。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(snapshotCount(applicationId)).isEqualTo(1);

        returnForRevision(applicationId);

        // 未登录：401。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"), null),
                401, "AUTH_REQUIRED");

        // 所属团队负责人可见但不是原申请人：403。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(OWNER_A_USERNAME)), 403, "FORBIDDEN");
        // 同团队其他成员看不到他人申请：按不可见 404 处理。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 其他团队负责人与无团队身份账号：同样 404。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 申请编号不存在或非法：与详情接口同口径 404。
        assertError(put(resubmissionPath(999999L), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(put("/api/v1/applications/abc/resubmission",
                resubmissionBody(revisedOfferId, "2000.00", "20"), login(MEMBER_A1_USERNAME)),
                404, "APPLICATION_NOT_FOUND");

        // 入参非法：缺方案、金额缺失/为负/三位小数、时长为零，均 422。
        assertError(put(resubmissionPath(applicationId), "{\"requestedAmount\":\"2000.00\","
                + "\"rentalDurationHours\":\"20\"}", login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(null, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, null, "20"),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "-1.00", "20"),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "12.345", "20"),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "0"),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        // 请求体缺失：与提交、决策入口同口径 422，不用容器默认错误页。
        assertError(put(resubmissionPath(applicationId), "", login(MEMBER_A1_USERNAME)),
                422, "INVALID_INPUT");

        // 报价到期：不能作为重提依据，409 要求更新报价。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(expiredOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 409, "QUOTE_UPDATE_REQUIRED");
        // 币种不一致：沿用提交口径拒绝。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(nonCnyOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 404, "OFFER_NOT_FOUND");
        // 方案不存在：404。
        assertError(put(resubmissionPath(applicationId), resubmissionBody(999999L, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 404, "OFFER_NOT_FOUND");

        // 以上全部失败：仍为待修改，只有首版快照，退回记录一笔，两级预算占用不变。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
        assertThat(snapshotCount(applicationId)).isEqualTo(1);
        assertThat(snapshotColumn(applicationId, 1, "offer_id")).isEqualTo(String.valueOf(originalOfferId));
        assertThat(snapshotColumn(applicationId, 1, "requested_amount")).isEqualTo("1894.00");
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(requestedAmountOf(applicationId)).isEqualByComparingTo("1894.00");
        assertThat(rentalDurationOf(applicationId)).isEqualByComparingTo("24");
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void returnRequiresPendingApprovalAndReasonAndKeepsRejectBranch() throws Exception {
        long applicationId = submitPendingApplication();

        // 未登录：401。
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", RETURN_REASON), null),
                401, "AUTH_REQUIRED");
        // 申请人本人不是负责人：可见但无审批权限，403。
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", RETURN_REASON),
                login(MEMBER_A1_USERNAME)), 403, "FORBIDDEN");
        // 其他团队负责人：不可见，404。
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", RETURN_REASON),
                login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 退回原因必填：缺失与空白都按 422。
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", null), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", "   "), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        // 以上失败均不改变状态与审批记录。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("approval_record")).isZero();

        // 正常退回：转为待修改。
        returnForRevision(applicationId);

        // 待修改不是待审批：重复退回、拒绝与批准都按 409 拒绝状态流转。
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", "重复退回"),
                login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "退回后拒绝"),
                login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
        assertThat(countOf("approval_record")).as("失败的流转不追加审批记录").isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void applicantWithoutActiveMembershipCannotResubmit() throws Exception {
        long applicationId = submitPendingApplication();
        returnForRevision(applicationId);

        // 成员关系失效：原申请人与申请不再有查看关系，重提按不可见 404 拒绝（与详情同口径）。
        jdbcTemplate.update("UPDATE team_membership SET status = 'REMOVED' WHERE team_id = ? AND account_id = ?",
                teamAId, memberA1Id);

        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
        assertThat(snapshotCount(applicationId)).isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void rejectedApplicationCannotBeResubmitted() throws Exception {
        long applicationId = submitPendingApplication();

        // 已拒绝为终态：重提按 409 INVALID_TRANSITION 拒绝，不新增快照、不改状态。
        HttpResponse<String> rejected = post(decisionPath(applicationId),
                decisionBody("REJECT", "方案与项目需求不符"), login(OWNER_A_USERNAME));
        assertThat(rejected.statusCode()).isEqualTo(200);
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");

        assertError(put(resubmissionPath(applicationId), resubmissionBody(revisedOfferId, "2000.00", "20"),
                login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");
        assertThat(snapshotCount(applicationId)).isEqualTo(1);
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    // ---- 夹具 ----

    /** 用 02 票的真实提交入口准备一笔待审批申请（8 卡方案，24 小时，申请 1894.00），返回编号。 */
    private long submitPendingApplication() throws Exception {
        HttpResponse<String> response = post(submissionPath(teamAId),
                submissionBody(projectA1Id, originalOfferId, "1894.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 用 03 票的真实决策入口把申请退回为待修改。 */
    private void returnForRevision(long applicationId) throws Exception {
        HttpResponse<String> response = post(decisionPath(applicationId),
                decisionBody("RETURN", RETURN_REASON), login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("退回夹具应成功返回 200").isEqualTo(200);
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
    }

    private long register(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("注册账号 %s 应成功", username).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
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

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOffer(String platformName, int gpuCount, BigDecimal unitPrice, BigDecimal fixedFee,
                             BigDecimal mandatoryFee, String currency, LocalDateTime verifiedAt,
                             LocalDateTime expiresAt) {
        int seq = ++offerSequence;
        String platformSource = "https://return-platform.example/" + platformName + "-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES (?, ?, 24, TRUE)
                """, platformName, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/return-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://return-platform.example/offer-" + gpuCount + "-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, ?, ?, ?, ?, 'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, gpuCount, gpuCount + " x 32 vCPU / 256GB", offerSource,
                offerSource + "/order");
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR', ?, ?, ?, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee,
                BigDecimal.valueOf(gpuCount).setScale(4), mandatoryFee,
                Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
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

    private String statusOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM compute_application WHERE id = ?", String.class, applicationId);
    }

    private Long offerIdOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT offer_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private Long applicantOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT applicant_account_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private BigDecimal requestedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT requested_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private BigDecimal rentalDurationOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT rental_duration_hours FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private Timestamp recordedAtOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT recorded_at FROM compute_application WHERE id = ?", Timestamp.class, applicationId);
    }

    private long snapshotCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM application_snapshot WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private String snapshotColumn(long applicationId, int revision, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM application_snapshot WHERE application_id = ? AND revision = ?",
                String.class, applicationId, revision);
    }

    private java.time.Instant snapshotVerifiedAt(long applicationId, int revision) {
        Timestamp verifiedAt = jdbcTemplate.queryForObject(
                "SELECT verified_at FROM application_snapshot WHERE application_id = ? AND revision = ?",
                Timestamp.class, applicationId, revision);
        return verifiedAt == null ? null : verifiedAt.toInstant();
    }

    private String recordColumn(long applicationId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ?",
                String.class, applicationId);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String submissionPath(long teamId) {
        return "/api/v1/teams/" + teamId + "/applications";
    }

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String resubmissionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/resubmission";
    }

    private String submissionBody(Long projectId, Long offerId, String requestedAmount, String durationHours)
            throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectId));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", requestedAmount);
        body.put("rentalDurationHours", durationHours);
        return objectMapper.writeValueAsString(body);
    }

    private String resubmissionBody(Long offerId, String requestedAmount, String durationHours)
            throws Exception {
        Map<String, String> body = new HashMap<>();
        if (offerId != null) {
            body.put("offerId", String.valueOf(offerId));
        }
        if (requestedAmount != null) {
            body.put("requestedAmount", requestedAmount);
        }
        if (durationHours != null) {
            body.put("rentalDurationHours", durationHours);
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

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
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

    private JsonNode detailData(long applicationId, String sessionId) throws Exception {
        HttpResponse<String> response = get("/api/v1/applications/" + applicationId, sessionId);
        assertThat(response.statusCode()).as("申请详情应成功").isEqualTo(200);
        return dataOf(response);
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody)), sessionId);
    }

    private HttpResponse<String> put(String path, String jsonBody, String sessionId) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody)), sessionId);
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url(path))).GET(), sessionId);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String sessionId) throws Exception {
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("账号 %s 应能实际登录", username).isEqualTo(200);
        return extractSessionId(response);
    }

    private String extractSessionId(HttpResponse<String> response) {
        for (String cookie : response.headers().allValues("set-cookie")) {
            if (cookie.startsWith("JSESSIONID=")) {
                String value = cookie.substring("JSESSIONID=".length());
                int separator = value.indexOf(';');
                return separator < 0 ? value : value.substring(0, separator);
            }
        }
        return null;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
