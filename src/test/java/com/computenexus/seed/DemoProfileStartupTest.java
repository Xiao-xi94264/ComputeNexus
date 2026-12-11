package com.computenexus.seed;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 正式可运行入口验收：显式启用 demo profile 并给出外部配置的演示密码后，
 * 应用启动即完成基础种子数据加载（无需额外调用接口或脚本）。
 * 演示密码在运行时注入，测试源码与配置中都不出现固定口令。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed-profile;DB_CLOSE_DELAY=-1;MODE=MySQL")
@ActiveProfiles("demo")
class DemoProfileStartupTest {

    @DynamicPropertySource
    static void demoPasswordProperty(DynamicPropertyRegistry registry) {
        registry.add("computenexus.seed.demo-password", () -> SeedFixtures.DEMO_PASSWORD);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void demoProfileLoadsSeedDataOnStartup() {
        // 负责人账号、团队负责人关联与演示团队标记都已就绪。
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT t.simulated_business_data FROM team t
                        JOIN account a ON a.id = t.owner_account_id
                        WHERE a.username = ?
                        """, Boolean.class, "demo-owner")).isTrue();

        // 所属项目已归属演示团队，普通成员关系为有效成员。
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM project p
                        JOIN team t ON t.id = p.team_id
                        JOIN account a ON a.id = t.owner_account_id
                        WHERE a.username = ?
                        """, Long.class, "demo-owner")).isEqualTo(2L);
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM team_membership m
                        JOIN account a ON a.id = m.account_id
                        WHERE a.username = ? AND m.status = 'ACTIVE'
                        """, Long.class, "demo-member")).isEqualTo(1L);
    }
}
