package com.computenexus.expenses;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.DriverManager;

import static org.assertj.core.api.Assertions.assertThat;

class ExpenseOriginalRegistrarMigrationTest {

    @Test
    void upgradeBackfillsOnlyExpensesWhoseOriginalRegistrarIsKnown() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:expense_original_registrar_migration")) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("CREATE TABLE account (id BIGINT PRIMARY KEY)");
            jdbc.execute("""
                    CREATE TABLE expense (
                        id BIGINT PRIMARY KEY,
                        registrar_account_id BIGINT NOT NULL REFERENCES account (id),
                        return_reason VARCHAR(512)
                    )
                    """);
            jdbc.update("INSERT INTO account (id) VALUES (10), (20)");
            jdbc.update("""
                    INSERT INTO expense (id, registrar_account_id, return_reason)
                    VALUES (1, 10, NULL), (2, 20, '补充凭证')
                    """);

            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V22__preserve_original_expense_registrar.sql"));

            assertThat(jdbc.queryForObject("SELECT original_registrar_account_id FROM expense WHERE id = 1",
                    Long.class)).isEqualTo(10L);
            assertThat(jdbc.queryForObject("SELECT original_registrar_account_id FROM expense WHERE id = 2",
                    Long.class)).isNull();
            assertThat(jdbc.queryForObject("SELECT registrar_account_id FROM expense WHERE id = 2",
                    Long.class)).isEqualTo(20L);
        }
    }
}
