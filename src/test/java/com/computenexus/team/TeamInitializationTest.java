package com.computenexus.team;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.TeamRepository;
import com.computenexus.service.TeamService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 团队初始化集成验收测试，对应 04 票：初始化团队并建立团队负责人身份。
 * 使用真实 H2 + Flyway 迁移，通过应用内部的团队初始化入口写入，再用数据库联查核对结果。
 */
@SpringBootTest
class TeamInitializationTest {

    private static final String PASSWORD_HASH = "pbkdf2sha256:600000:c2FsdA==:aGFzaA==";

    @Autowired
    private TeamService teamService;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 共享 H2 内存库在测试类之间保留数据：用例前后都清空，且按外键方向先清 team 再清 account，
     * 避免本类的团队记录阻塞其他测试类对 account 表的清理。
     */
    @BeforeEach
    @AfterEach
    void cleanTeamAndAccountTables() {
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void initializationLinksExistingAccountAsTeamOwner() {
        Account owner = accountRepository.save(new Account("owner-alice", PASSWORD_HASH));

        Team team = teamService.initializeTeam("计算中心团队", owner.getId());

        // 团队编号由持久化生成，必须可回查。
        assertThat(team.getId()).isNotNull();
        assertThat(team.getName()).isEqualTo("计算中心团队");
        assertThat(team.getOwnerAccountId()).isEqualTo(owner.getId());
        assertThat(team.isSimulatedBusinessData()).isFalse();

        TeamRow row = jdbcTemplate.queryForObject(
                "SELECT t.id, t.name, t.owner_account_id, t.simulated_business_data, a.username "
                        + "FROM team t JOIN account a ON a.id = t.owner_account_id WHERE t.id = ?",
                (rs, rowNum) -> new TeamRow(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getLong("owner_account_id"),
                        rs.getBoolean("simulated_business_data"),
                        rs.getString("username")),
                team.getId());

        assertThat(row).isNotNull();
        assertThat(row.teamId()).isEqualTo(team.getId());
        assertThat(row.name()).isEqualTo("计算中心团队");
        assertThat(row.ownerAccountId()).isEqualTo(owner.getId());
        assertThat(row.ownerUsername()).isEqualTo("owner-alice");
        assertThat(row.simulatedBusinessData()).isFalse();
        assertThat(countTeams()).isEqualTo(1L);
    }

    @Test
    void unknownOwnerAccountIsRejectedWithoutLeavingTeamOrAssociation() {
        assertThatThrownBy(() -> teamService.initializeTeam("无主团队", 999_999L))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(biz.getMessage()).isEqualTo("团队负责人账号不存在");
                });

        // 失败后数据库不得留下残缺团队或孤立关联。
        assertThat(countTeams()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team t LEFT JOIN account a ON a.id = t.owner_account_id "
                        + "WHERE a.id IS NULL", Long.class)).isZero();
    }

    @Test
    void databaseForeignKeyRejectsUnknownOwnerAccount() {
        // 绕过服务校验直接写库，验证持久化层自身的约束。
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO team (name, owner_account_id, simulated_business_data) VALUES (?, ?, ?)",
                "外键校验团队", 999_999L, false))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(countTeams()).isZero();
    }

    @Test
    void invalidTeamNameIsRejectedBeforePersisting() {
        Account owner = accountRepository.save(new Account("owner-bob", PASSWORD_HASH));

        assertThatThrownBy(() -> teamService.initializeTeam("   ", owner.getId()))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                    assertThat(biz.getMessage()).isEqualTo("团队名称不能为空");
                });

        // 名称超过 VARCHAR(255) 时给出参数错误，而不是让持久层异常穿透。
        String tooLongName = "长".repeat(256);
        assertThatThrownBy(() -> teamService.initializeTeam(tooLongName, owner.getId()))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));

        assertThat(countTeams()).isZero();
    }

    @Test
    void onlyTeamNumberIsUniqueSoNameAndOwnerMayRepeat() {
        Account owner = accountRepository.save(new Account("owner-carol", PASSWORD_HASH));
        Account otherOwner = accountRepository.save(new Account("owner-dave", PASSWORD_HASH));

        // 按规格只要求团队编号唯一：同名团队、同一账号负责多个团队都不额外限制。
        Team first = teamService.initializeTeam("同名团队", owner.getId());
        Team second = teamService.initializeTeam("同名团队", owner.getId());
        Team third = teamService.initializeTeam("同名团队", otherOwner.getId());

        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(third.getId()).isNotEqualTo(second.getId());
        assertThat(countTeams()).isEqualTo(3L);
    }

    @Test
    void simulatedBusinessDataFlagRoundTripsThroughRepository() {
        Account owner = accountRepository.save(new Account("owner-erin", PASSWORD_HASH));
        Team demoTeam = new Team("演示团队", owner.getId());
        demoTeam.setSimulatedBusinessData(true);

        Team saved = teamRepository.save(demoTeam);

        Boolean flag = jdbcTemplate.queryForObject(
                "SELECT simulated_business_data FROM team WHERE id = ?", Boolean.class, saved.getId());
        assertThat(flag).isTrue();
    }

    private long countTeams() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM team", Long.class);
        return count == null ? 0L : count;
    }

    private record TeamRow(long teamId, String name, long ownerAccountId,
                           boolean simulatedBusinessData, String ownerUsername) {
    }
}
