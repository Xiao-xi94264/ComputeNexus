package com.computenexus.seed;

import com.computenexus.service.DemoSeedRunner;
import com.computenexus.service.FoundationSeedService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 默认配置启动验收：不启用演示种子入口时不写入任何演示账号，
 * 且演示密码缺失时正式种子入口在写库前就失败。
 * 使用全新内存库，确保「没有演示账号」不是上一个用例清表的结果。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed-default;DB_CLOSE_DELAY=-1;MODE=MySQL")
class DefaultStartupWithoutSeedTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void defaultStartupDoesNotWriteDemoSeedData() {
        // 默认启动不注册演示种子启动器。
        assertThat(applicationContext.getBeanNamesForType(DemoSeedRunner.class)).isEmpty();

        assertThat(SeedFixtures.count(jdbcTemplate, "account")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "project")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team_membership")).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account WHERE username LIKE 'demo-%'", Long.class)).isZero();
    }

    @Test
    void missingDemoPasswordIsRejectedBeforeAnyWrite() {
        assertThatThrownBy(() -> foundationSeedService.load("   "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("computenexus.seed.demo-password");

        assertThat(SeedFixtures.count(jdbcTemplate, "account")).isZero();
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isZero();
    }
}
