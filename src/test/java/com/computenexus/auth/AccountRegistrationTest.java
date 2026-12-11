package com.computenexus.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 账号注册集成验收测试，对应 02 票：注册使用唯一用户名的账号。
 * 真实走 MockMvc 的 HTTP 注册链路 + H2/Flyway 迁移 + JdbcTemplate 回查。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AccountRegistrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanAccountTable() {
        // 共享 H2 内存库在测试间保留数据，注册用例前清空账号表保证隔离。
        jdbcTemplate.update("DELETE FROM account");
    }

    private String registerJson(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private int countAccounts() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Integer.class);
        return count == null ? 0 : count;
    }

    @Test
    void registerSuccessReturns201WithPublicFieldsAndPersistsHashedPassword() throws Exception {
        int before = countAccounts();

        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("Alice", "S3cret!Pass")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.username").value("Alice"))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andReturn();

        // 响应体不得包含明文密码。
        String responseBody = result.getResponse().getContentAsString();
        assertThat(responseBody).doesNotContain("S3cret!Pass");

        assertThat(countAccounts()).isEqualTo(before + 1);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, username, password_hash FROM account WHERE UPPER(username) = UPPER(?)", "alice");
        assertThat(rows).hasSize(1);

        Map<String, Object> row = rows.get(0);
        assertThat(row.get("username")).isEqualTo("Alice");
        String storedHash = (String) row.get("password_hash");
        assertThat(storedHash).isNotEqualTo("S3cret!Pass");
        assertThat(storedHash).startsWith("pbkdf2sha256:");
    }

    @Test
    void duplicateUsernameIgnoringCaseReturns409AndKeepsOriginalAccount() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("Alice", "S3cret!Pass")))
                .andExpect(status().isCreated());

        Long originalId = jdbcTemplate.queryForObject(
                "SELECT id FROM account WHERE username = ?", Long.class, "Alice");
        String originalHash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, "Alice");

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("alice", "OtherPass123")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("409"));

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account WHERE UPPER(username) = UPPER(?)", Integer.class, "alice");
        assertThat(count).isEqualTo(1);

        Long idAfter = jdbcTemplate.queryForObject(
                "SELECT id FROM account WHERE username = ?", Long.class, "Alice");
        String hashAfter = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, "Alice");
        assertThat(idAfter).isEqualTo(originalId);
        assertThat(hashAfter).isEqualTo(originalHash);
    }

    @Test
    void emptyUsernameOrPasswordIsRejectedWithoutCreatingAccount() throws Exception {
        int before = countAccounts();

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("", "pass123")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("   ", "pass123")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("bob", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("bob", "   ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        assertThat(countAccounts()).isEqualTo(before);
    }

    @Test
    void databaseUniqueConstraintBackstopRejectsCaseInsensitiveDuplicate() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("Alice", "S3cret!Pass")))
                .andExpect(status().isCreated());

        Long originalId = jdbcTemplate.queryForObject(
                "SELECT id FROM account WHERE username = ?", Long.class, "Alice");
        String originalHash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, "Alice");

        // 数据库层兜底：直接插入大小写变体用户名，命中 uk_account_username_normalized 唯一约束。
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO account (username, password_hash) VALUES (?, ?)", "ALICE", "irrelevant-hash"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(countAccounts()).isEqualTo(1);
        Long idAfter = jdbcTemplate.queryForObject(
                "SELECT id FROM account WHERE username = ?", Long.class, "Alice");
        String hashAfter = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, "Alice");
        assertThat(idAfter).isEqualTo(originalId);
        assertThat(hashAfter).isEqualTo(originalHash);

        // 通过 HTTP 再注册冲突用户名，返回 409。
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("ALICE", "AnotherPass123")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("409"));
    }
}
