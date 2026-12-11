package com.computenexus;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 后端骨架集成验收测试，对应 01-backend-skeleton 的两条验收标准：
 * 1. 启动后端后，一次 HTTP 探活请求返回成功。
 * 2. 执行基础迁移后，能确认迁移记录，并通过既有连接读取项目数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
class BackendSkeletonTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void healthProbeReturnsSuccess() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void healthEndpointReturnsUnifiedResult() throws Exception {
        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data").value("ok"));
    }

    @Test
    void migrationRecordsArePersisted() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"success\" = TRUE", Integer.class);
        assertThat(count).isGreaterThanOrEqualTo(1);
    }

    @Test
    void projectDataCanBeReadThroughExistingConnection() {
        jdbcTemplate.update("INSERT INTO project (name) VALUES (?)", "演示项目");
        List<String> names = jdbcTemplate.queryForList(
                "SELECT name FROM project WHERE name = ?", String.class, "演示项目");
        assertThat(names).containsExactly("演示项目");
    }
}
