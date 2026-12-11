package com.computenexus.seed;

import com.computenexus.common.PasswordHasher;
import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.TeamRepository;
import com.computenexus.service.FoundationSeedService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 种子数据与既有账号同名时的处理：复用既有账号，不覆盖其密码与权限。
 * 使用独立内存库，先在库里放一个同名（大小写不同）的账号，再由正式种子入口加载。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed-conflict;DB_CLOSE_DELAY=-1;MODE=MySQL")
class FoundationSeedConflictTest {

    private static final String EXISTING_PASSWORD = "Existing!Owner-Pass";

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private PasswordHasher passwordHasher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void existingSameNameAccountKeepsPasswordAndAdminFlag() {
        // 既有账号：用户名大小写与种子不同，密码不同，并且是平台管理员。
        Account existing = new Account("DEMO-OWNER", passwordHasher.hash(EXISTING_PASSWORD));
        existing.setAdmin(true);
        Account saved = accountRepository.save(existing);

        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);

        // 不区分大小写判重：库里仍然只有一个该用户名的账号。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account WHERE UPPER(username) = UPPER(?)", Long.class, "demo-owner"))
                .isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class)).isEqualTo(4L);

        Account reused = accountRepository.findByUsernameIgnoreCase("demo-owner").orElseThrow();
        assertThat(reused.getId()).isEqualTo(saved.getId());
        // 密码哈希原样保留：既有密码仍可校验，演示密码对这个账号无效。
        assertThat(reused.getPasswordHash()).isEqualTo(saved.getPasswordHash());
        assertThat(passwordHasher.verify(EXISTING_PASSWORD, reused.getPasswordHash())).isTrue();
        assertThat(passwordHasher.verify(SeedFixtures.DEMO_PASSWORD, reused.getPasswordHash())).isFalse();
        // 管理员标记同样不被种子改写。
        assertThat(reused.isAdmin()).isTrue();

        // 团队直接以既有账号为负责人，不另建同名账号。
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM team t
                        JOIN account a ON a.id = t.owner_account_id
                        WHERE a.id = ?
                        """, Long.class, saved.getId())).isEqualTo(1L);
    }

    @Test
    void existingDemoTeamIsReusedAndMarkedAsSimulated() {
        // 既存团队：名称与负责人和种子一致，但不是本次种子写入，模拟业务数据标记仍为 FALSE。
        Account owner = accountRepository.save(new Account("demo-owner", passwordHasher.hash(EXISTING_PASSWORD)));
        Team existing = teamRepository.save(new Team("演示团队", owner.getId()));
        Timestamp createdAt = jdbcTemplate.queryForObject(
                "SELECT created_at FROM team WHERE id = ?", Timestamp.class, existing.getId());

        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);

        // 复用同一团队编号，不因名称相同就新建第二个团队。
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT simulated_business_data FROM team WHERE id = ?", Boolean.class, existing.getId())).isTrue();
        // 复用分支只改标记，既有记录的创建时间保持原值。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT created_at FROM team WHERE id = ?", Timestamp.class, existing.getId())).isEqualTo(createdAt);
        // 负责人账号同样被复用，不重复创建。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account WHERE UPPER(username) = UPPER(?)", Long.class, "demo-owner"))
                .isEqualTo(1L);
    }
}
