package com.computenexus.seed;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

/**
 * 种子数据测试共用的夹具。
 *
 * <p>演示密码在正式运行时由外部配置提供（computenexus.seed.demo-password）；
 * 测试侧不使用任何固定口令，每次运行随机生成，仓库里不保存可复用的明文凭据。
 */
final class SeedFixtures {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    static final String DEMO_PASSWORD = "demo-fixture-" + UUID.randomUUID();

    private SeedFixtures() {
    }

    /**
     * 统计表内记录数，供回滚与幂等断言复用。
     */
    static long count(JdbcTemplate jdbcTemplate, String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }
}
