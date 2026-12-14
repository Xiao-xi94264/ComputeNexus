package com.computenexus.applications;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Project;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.mapper.ProjectRepository;
import com.computenexus.service.ApplicationApprovalAccessService;
import com.computenexus.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 01 票验收：算力申请查询的本人与所属团队范围。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录：
 * 账号通过注册接口建立，团队与成员关系按票面允许的数据库准备方式写入测试库，
 * 算力申请记录同样直接写入迁移后的表，再通过 HTTP 读取，验证范围判定作用于持久化记录。
 *
 * <p>同队两名普通成员、所属团队负责人和另一团队身份各自独立登录，接口会话语义与生产一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationAccessTest {

    private static final String PASSWORD = "ApplicationAccess!2026";

    private static final String OWNER_A_USERNAME = "app-owner-a";

    private static final String MEMBER_A1_USERNAME = "app-member-a1";

    private static final String MEMBER_A2_USERNAME = "app-member-a2";

    private static final String OWNER_B_USERNAME = "app-owner-b";

    private static final String UNJOINED_USERNAME = "app-unjoined";

    private static final String ADMIN_USERNAME = "app-admin";

    private static final String TEAM_A_NAME = "申请团队A";

    private static final String TEAM_B_NAME = "申请团队B";

    /** 记录时间较早的一笔申请。 */
    private static final LocalDateTime RECORDED_EARLIER = LocalDateTime.of(2026, 12, 11, 9, 0);

    /** 记录时间较晚的一笔申请。 */
    private static final LocalDateTime RECORDED_LATER = LocalDateTime.of(2026, 12, 11, 10, 0);

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TeamService teamService;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private ApplicationApprovalAccessService applicationApprovalAccessService;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerAId;

    private Long memberA1Id;

    private Long memberA2Id;

    private Long ownerBId;

    private Long adminId;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long projectA2Id;

    private Long projectB1Id;

    private Long offerId;

    @BeforeEach
    void prepareAccountsAndTeams() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        memberA2Id = register(MEMBER_A2_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(UNJOINED_USERNAME);
        adminId = register(ADMIN_USERNAME);
        markAdmin(adminId);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("申请项目A1", teamAId);
        projectA2Id = newProject("申请项目A2", teamAId);
        projectB1Id = newProject("申请项目B1", teamBId);

        // 同队两名普通成员；管理员以普通成员身份加入同一团队，用于验证「按实际团队身份」取权限。
        insertMembership(teamAId, memberA1Id, TeamMembershipStatus.ACTIVE);
        insertMembership(teamAId, memberA2Id, TeamMembershipStatus.ACTIVE);
        insertMembership(teamAId, adminId, TeamMembershipStatus.ACTIVE);

        offerId = insertOffer();
    }

    @AfterEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM compute_application");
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
    void teamOwnerSeesOwnTeamApplicationsWhileEachMemberSeesOnlyOwn() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);
        long applicationOfMemberA2 = insertApplication(teamAId, projectA2Id, memberA2Id,
                "APPROVED", new BigDecimal("200.00"), new BigDecimal("200.00"), RECORDED_LATER);
        long applicationOfTeamB = insertApplication(teamBId, projectB1Id, ownerBId,
                "PENDING_APPROVAL", new BigDecimal("300.00"), null, RECORDED_EARLIER);

        // 负责人：所属团队全部申请，按记录时间降序排列，不包含其他团队的申请。
        JsonNode ownerView = listData(teamAId, login(OWNER_A_USERNAME));
        assertThat(applicationIds(ownerView)).containsExactly(applicationOfMemberA2, applicationOfMemberA1);
        assertThat(ownerView.path("totalItems").asLong()).isEqualTo(2);
        JsonNode newest = ownerView.path("items").get(0);
        assertThat(newest.path("applicationId").asLong()).isEqualTo(applicationOfMemberA2);
        assertThat(newest.path("teamId").asLong()).isEqualTo(teamAId);
        assertThat(newest.path("projectId").asLong()).isEqualTo(projectA2Id);
        assertThat(newest.path("projectName").asText()).isEqualTo("申请项目A2");
        assertThat(newest.path("applicantAccountId").asLong()).isEqualTo(memberA2Id);
        assertThat(newest.path("applicantUsername").asText()).isEqualTo(MEMBER_A2_USERNAME);
        assertThat(newest.path("status").asText()).isEqualTo("APPROVED");
        assertThat(newest.path("requestedAmount").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(newest.path("currency").asText()).isEqualTo("CNY");

        // 同队两名普通成员：各自只看到本人申请。
        JsonNode firstMemberView = listData(teamAId, login(MEMBER_A1_USERNAME));
        assertThat(applicationIds(firstMemberView)).containsExactly(applicationOfMemberA1);
        assertThat(firstMemberView.path("totalItems").asLong()).isEqualTo(1);

        JsonNode secondMemberView = listData(teamAId, login(MEMBER_A2_USERNAME));
        assertThat(applicationIds(secondMemberView)).containsExactly(applicationOfMemberA2);
        assertThat(secondMemberView.path("totalItems").asLong()).isEqualTo(1);

        // 另一团队的申请只在另一团队负责人的列表里出现。
        JsonNode otherTeamView = listData(teamBId, login(OWNER_B_USERNAME));
        assertThat(applicationIds(otherTeamView)).containsExactly(applicationOfTeamB);

        // 读取不改变记录：状态与批准金额保持写入值。
        assertThat(savedStatus(applicationOfMemberA1)).isEqualTo("PENDING_APPROVAL");
        assertThat(savedApprovedAmount(applicationOfMemberA1)).isNull();
        assertThat(savedStatus(applicationOfMemberA2)).isEqualTo("APPROVED");
    }

    @Test
    void listRejectsCallersOutsideTeamScopeAndReportsMissingTeamAndInvalidInput() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);

        // 未登录：即使团队与申请都存在，也先按未登录拒绝。
        assertError(get(listPath(teamAId), null), 401, "AUTH_REQUIRED");

        // 已登录但没有该团队身份：个人用户与其他团队负责人都没有查看权限。
        assertError(get(listPath(teamAId), login(UNJOINED_USERNAME)), 403, "FORBIDDEN");
        assertError(get(listPath(teamAId), login(OWNER_B_USERNAME)), 403, "FORBIDDEN");

        // 团队不存在：与团队无关的调用者拿到明确的团队不存在结果。
        assertError(get(listPath(999_999L), login(OWNER_A_USERNAME)), 404, "TEAM_NOT_FOUND");

        // 编号与筛选非法：400，且响应不携带任何申请。
        String ownerSession = login(OWNER_A_USERNAME);
        assertError(get(listPath(teamAId) + "?page=0", ownerSession), 400, "INVALID_INPUT");
        assertError(get(listPath(teamAId) + "?pageSize=101", ownerSession), 400, "INVALID_INPUT");
        assertError(get(listPath(teamAId) + "?page=abc", ownerSession), 400, "INVALID_INPUT");
        assertError(get(listPath(teamAId) + "?projectId=abc", ownerSession), 400, "INVALID_INPUT");
        assertError(get(listPath(teamAId) + "?status=NOPE", ownerSession), 400, "INVALID_INPUT");
        assertError(get("/api/v1/teams/abc/applications", ownerSession), 400, "INVALID_INPUT");

        // 失败请求不改变记录。
        assertThat(savedStatus(applicationOfMemberA1)).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void detailIsVisibleOnlyToApplicantAndOwnTeamOwner() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);

        // 申请人本人：200，字段来自持久化记录。
        JsonNode own = detailData(applicationOfMemberA1, login(MEMBER_A1_USERNAME));
        assertThat(own.path("applicationId").asLong()).isEqualTo(applicationOfMemberA1);
        assertThat(own.path("teamId").asLong()).isEqualTo(teamAId);
        assertThat(own.path("projectId").asLong()).isEqualTo(projectA1Id);
        assertThat(own.path("projectName").asText()).isEqualTo("申请项目A1");
        assertThat(own.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(own.path("applicantUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);
        assertThat(own.path("handlerAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(own.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(own.path("requestedAmount").decimalValue()).isEqualByComparingTo("100.00");
        // 尚未批准：批准金额省略，调用方据「缺失」判断还没有批准额度。
        assertThat(own.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(own.path("currency").asText()).isEqualTo("CNY");
        assertThat(own.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("24.00");
        assertThat(own.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(Instant.parse(own.path("recordedAt").asText())).isEqualTo(savedRecordedAt(applicationOfMemberA1));

        // 所属团队负责人：可查看本团队其他成员的申请。
        JsonNode ownerView = detailData(applicationOfMemberA1, login(OWNER_A_USERNAME));
        assertThat(ownerView.path("applicationId").asLong()).isEqualTo(applicationOfMemberA1);
        assertThat(ownerView.path("applicantUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);

        // 不可见的身份一律返回与其他团队的申请一致的结果，不泄露编号是否存在。
        HttpResponse<String> otherMember = get(detailPath(applicationOfMemberA1), login(MEMBER_A2_USERNAME));
        assertError(otherMember, 404, "APPLICATION_NOT_FOUND");
        assertError(get(detailPath(applicationOfMemberA1), login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(get(detailPath(applicationOfMemberA1), login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 管理员在本团队只是普通成员：管理员标记不扩大查看范围。
        assertError(get(detailPath(applicationOfMemberA1), login(ADMIN_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 未知与非法编号：与不可见响应完全一致。
        HttpResponse<String> unknown = get(detailPath(9_999_999L), login(MEMBER_A1_USERNAME));
        assertError(unknown, 404, "APPLICATION_NOT_FOUND");
        assertThat(objectMapper.readTree(unknown.body())).isEqualTo(objectMapper.readTree(otherMember.body()));
        assertError(get("/api/v1/applications/abc", login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 未登录：先按未登录拒绝，不读取记录。
        assertError(get(detailPath(applicationOfMemberA1), null), 401, "AUTH_REQUIRED");

        // 读取不改变记录。
        assertThat(savedStatus(applicationOfMemberA1)).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void applicantWhoLeftTheTeamCanNoLongerReadOwnApplication() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);
        assertThat(detailData(applicationOfMemberA1, login(MEMBER_A1_USERNAME))
                .path("applicationId").asLong()).isEqualTo(applicationOfMemberA1);

        // 成员关系失效后本人失去所属团队的成员查看权限，申请由负责人保留查阅。
        jdbcTemplate.update("UPDATE team_membership SET status = ? WHERE team_id = ? AND account_id = ?",
                TeamMembershipStatus.REMOVED.name(), teamAId, memberA1Id);

        assertError(get(detailPath(applicationOfMemberA1), login(MEMBER_A1_USERNAME)),
                404, "APPLICATION_NOT_FOUND");
        assertError(get(listPath(teamAId), login(MEMBER_A1_USERNAME)), 403, "FORBIDDEN");
        assertThat(detailData(applicationOfMemberA1, login(OWNER_A_USERNAME))
                .path("applicationId").asLong()).isEqualTo(applicationOfMemberA1);
    }

    @Test
    void approvalPermissionGuardAllowsOnlyOwnTeamOwner() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);

        // 所属团队负责人通过校验，并取回申请供审批入口使用；校验本身不改变记录。
        ComputeApplication approvable = applicationApprovalAccessService.requireApprover(applicationOfMemberA1,
                ownerAId);
        assertThat(approvable.getId()).isEqualTo(applicationOfMemberA1);
        assertThat(approvable.getStatus()).isEqualTo(ComputeApplicationStatus.PENDING_APPROVAL);
        assertThat(savedStatus(applicationOfMemberA1)).isEqualTo("PENDING_APPROVAL");

        // 普通成员不能审批：申请人可见但无审批权，得到拒绝。
        assertApprovalForbidden(applicationOfMemberA1, memberA1Id);
        // 其他成员、管理员（本团队只是成员）、其他团队负责人与无团队身份账号看不到这笔申请，
        // 审批门禁与查询入口一致，按不可见返回，不泄露编号是否存在。
        assertApprovalInvisible(applicationOfMemberA1, memberA2Id);
        assertApprovalInvisible(applicationOfMemberA1, adminId);
        assertApprovalInvisible(applicationOfMemberA1, ownerBId);
        assertApprovalInvisible(applicationOfMemberA1, accountId(UNJOINED_USERNAME));

        // 申请不存在：与不可见结果一致。
        assertThatThrownBy(() -> applicationApprovalAccessService.requireApprover(9_999_999L, ownerAId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.APPLICATION_NOT_FOUND));

        // 被拒绝的审批尝试不改变申请状态。
        assertThat(savedStatus(applicationOfMemberA1)).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void listAppliesProjectAndStatusFiltersWithStablePaging() throws Exception {
        long earliest = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_APPROVAL", new BigDecimal("100.00"), null, RECORDED_EARLIER);
        long revised = insertApplication(teamAId, projectA1Id, memberA1Id,
                "PENDING_REVISION", new BigDecimal("150.00"), null, RECORDED_LATER);
        long approved = insertApplication(teamAId, projectA2Id, memberA2Id,
                "APPROVED", new BigDecimal("200.00"), new BigDecimal("200.00"), RECORDED_LATER);
        String ownerSession = login(OWNER_A_USERNAME);

        // 项目筛选：只返回该项目下的申请，记录时间相同则按编号倒序。
        JsonNode byProject = listData(listPath(teamAId) + "?projectId=" + projectA1Id, ownerSession);
        assertThat(applicationIds(byProject)).containsExactly(revised, earliest);
        assertThat(byProject.path("totalItems").asLong()).isEqualTo(2);

        // 状态筛选：只返回指定状态的申请。
        JsonNode byStatus = listData(listPath(teamAId) + "?status=APPROVED", ownerSession);
        assertThat(applicationIds(byStatus)).containsExactly(approved);

        // 项目与状态可组合。
        JsonNode byProjectAndStatus = listData(listPath(teamAId) + "?projectId=" + projectA1Id + "&status=PENDING_REVISION",
                ownerSession);
        assertThat(applicationIds(byProjectAndStatus)).containsExactly(revised);

        // 其他团队的项目编号只是筛不出记录，不泄露该项目是否存在。
        JsonNode otherTeamProject = listData(listPath(teamAId) + "?projectId=" + projectB1Id, ownerSession);
        assertThat(applicationIds(otherTeamProject)).isEmpty();
        assertThat(otherTeamProject.path("totalItems").asLong()).isZero();

        // 分页：单页 2 条，第 1 页取最新两条，第 2 页取剩下一条，第 3 页为空。
        JsonNode firstPage = listData(listPath(teamAId) + "?page=1&pageSize=2", ownerSession);
        assertThat(applicationIds(firstPage)).containsExactly(approved, revised);
        assertThat(firstPage.path("page").asInt()).isEqualTo(1);
        assertThat(firstPage.path("pageSize").asInt()).isEqualTo(2);
        assertThat(firstPage.path("totalItems").asLong()).isEqualTo(3);
        assertThat(firstPage.path("totalPages").asInt()).isEqualTo(2);

        JsonNode secondPage = listData(listPath(teamAId) + "?page=2&pageSize=2", ownerSession);
        assertThat(applicationIds(secondPage)).containsExactly(earliest);
        assertThat(secondPage.path("totalItems").asLong()).isEqualTo(3);

        JsonNode beyondLastPage = listData(listPath(teamAId) + "?page=3&pageSize=2", ownerSession);
        assertThat(applicationIds(beyondLastPage)).isEmpty();
        assertThat(beyondLastPage.path("totalItems").asLong()).isEqualTo(3);

        // 普通成员的分页只统计本人申请，不把他人的记录计入总数。
        JsonNode memberPage = listData(listPath(teamAId) + "?page=1&pageSize=1", login(MEMBER_A1_USERNAME));
        assertThat(applicationIds(memberPage)).containsExactly(revised);
        assertThat(memberPage.path("totalItems").asLong()).isEqualTo(2);
        assertThat(memberPage.path("totalPages").asInt()).isEqualTo(2);
    }

    @Test
    void administratorTakesPermissionsFromActualTeamIdentity() throws Exception {
        insertApplication(teamAId, projectA1Id, memberA1Id, "PENDING_APPROVAL",
                new BigDecimal("100.00"), null, RECORDED_EARLIER);
        long adminApplication = insertApplication(teamAId, projectA2Id, adminId, "PENDING_APPROVAL",
                new BigDecimal("120.00"), null, RECORDED_LATER);

        // 管理员在本团队只是普通成员：只看到本人申请，管理员标记不扩大范围。
        JsonNode adminAsMember = listData(teamAId, login(ADMIN_USERNAME));
        assertThat(applicationIds(adminAsMember)).containsExactly(adminApplication);
        assertThat(adminAsMember.path("totalItems").asLong()).isEqualTo(1);

        // 管理员在其他团队没有身份：按无团队身份拒绝。
        assertError(get(listPath(teamBId), login(ADMIN_USERNAME)), 403, "FORBIDDEN");

        // 管理员成为另一团队负责人后，按负责人身份看到该团队全部申请。
        long teamCId = newTeam("申请团队C", adminId);
        long projectC1Id = newProject("申请项目C1", teamCId);
        long unjoinedId = accountId(UNJOINED_USERNAME);
        long teamCApplication = insertApplication(teamCId, projectC1Id, unjoinedId, "PENDING_APPROVAL",
                new BigDecimal("300.00"), null, RECORDED_EARLIER);

        JsonNode adminAsOwner = listData(teamCId, login(ADMIN_USERNAME));
        assertThat(applicationIds(adminAsOwner)).containsExactly(teamCApplication);
        assertThat(adminAsOwner.path("items").get(0).path("applicantUsername").asText())
                .isEqualTo(UNJOINED_USERNAME);
    }

    // ---- 夹具 ----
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
        Team team = teamService.initializeTeam(name, ownerAccountId);
        return team.getId();
    }

    private long newProject(String name, Long teamId) {
        return projectRepository.save(new Project(name, teamId)).getId();
    }

    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
    }

    /**
     * 写入一条可展示的最低报价，供申请记录引用算力租赁方案。
     */
    private long insertOffer() {
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('申请平台', 'https://application-platform.example', 24, TRUE)
                """);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = 'https://application-platform.example'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', 'https://vendor.example/application-a100')
                """);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = 'https://vendor.example/application-a100'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', 'https://application-platform.example/a100-8',
                        'https://application-platform.example/a100-8/order', 'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = 'https://application-platform.example/a100-8'", Long.class);
    }

    private long insertApplication(Long teamId, Long projectId, Long applicantAccountId, String status,
                                   BigDecimal requestedAmount, BigDecimal approvedAmount, LocalDateTime recordedAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO compute_application
                        (team_id, project_id, applicant_account_id, handler_account_id, offer_id,
                         requested_amount, approved_amount, currency, rental_duration_hours, status, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, teamId);
            statement.setLong(2, projectId);
            statement.setLong(3, applicantAccountId);
            statement.setLong(4, applicantAccountId);
            statement.setLong(5, offerId);
            statement.setBigDecimal(6, requestedAmount);
            statement.setBigDecimal(7, approvedAmount);
            statement.setString(8, "CNY");
            statement.setBigDecimal(9, new BigDecimal("24.00"));
            statement.setString(10, status);
            statement.setTimestamp(11, Timestamp.valueOf(recordedAt));
            return statement;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    // ---- HTTP ----

    private JsonNode listData(Long teamId, String sessionId) throws Exception {
        return listData(listPath(teamId), sessionId);
    }

    /**
     * 按完整路径（含筛选与分页参数）取团队申请列表。
     */
    private JsonNode listData(String path, String sessionId) throws Exception {
        HttpResponse<String> response = get(path, sessionId);
        assertThat(response.statusCode()).as("团队申请列表应成功").isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private String listPath(long teamId) {
        return "/api/v1/teams/" + teamId + "/applications";
    }

    private JsonNode detailData(long applicationId, String sessionId) throws Exception {
        HttpResponse<String> response = get(detailPath(applicationId), sessionId);
        assertThat(response.statusCode()).as("申请详情应成功").isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private String detailPath(long applicationId) {
        return "/api/v1/applications/" + applicationId;
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode) throws Exception {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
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
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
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

    private List<Long> applicationIds(JsonNode pageData) {
        List<Long> ids = new ArrayList<>();
        pageData.path("items").forEach(item -> ids.add(item.path("applicationId").asLong()));
        return ids;
    }

    private String savedStatus(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM compute_application WHERE id = ?",
                String.class, applicationId);
    }

    private BigDecimal savedApprovedAmount(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT approved_amount FROM compute_application WHERE id = ?",
                BigDecimal.class, applicationId);
    }

    private Instant savedRecordedAt(long applicationId) {
        Timestamp recordedAt = jdbcTemplate.queryForObject(
                "SELECT recorded_at FROM compute_application WHERE id = ?", Timestamp.class, applicationId);
        return recordedAt.toInstant();
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    /**
     * 审批权限校验是随后审批入口共用的门禁：可见但没有审批权的普通成员在此处就被拒绝。
     */
    private void assertApprovalForbidden(long applicationId, long accountId) {
        assertThatThrownBy(() -> applicationApprovalAccessService.requireApprover(applicationId, accountId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.APPLICATION_FORBIDDEN));
    }

    /**
     * 超出查看范围的调用者连申请是否存在都不应得知。
     */
    private void assertApprovalInvisible(long applicationId, long accountId) {
        assertThatThrownBy(() -> applicationApprovalAccessService.requireApprover(applicationId, accountId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.APPLICATION_NOT_FOUND));
    }
}
