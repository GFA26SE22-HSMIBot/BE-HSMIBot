package com.hsmibot.mission;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import java.sql.*;
import java.util.UUID;

/**
 * Opt-in PostgreSQL run. Creates/drops only a unique test schema; never migrates public.
 * PG_AUTH_TEST_URL, PG_AUTH_TEST_USERNAME, PG_AUTH_TEST_PASSWORD configure the database.
 */
@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresWorkflowExecutionIntegrationTest extends WorkflowExecutionIntegrationTest {
    private static final String SCHEMA = "workflow_execution_test_" + UUID.randomUUID().toString().replace("-", "");
    private static String env(String key, String fallback) {
        return System.getenv().getOrDefault(key, fallback);
    }
    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),
            env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")), env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")));
    }
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + SCHEMA);
        }
        com.hsmibot.support.PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"), env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")), env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")), SCHEMA);
        String url = System.getenv("PG_AUTH_TEST_URL");
        properties.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
        properties.add("spring.datasource.username", () -> env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")));
        properties.add("spring.datasource.password", () -> env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")));
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.flyway.schemas", () -> SCHEMA);
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("app.auth.jwt-secret", () -> "dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
        properties.add("app.auth.cookie-secure", () -> false);
        properties.add("app.identity.otp-secret", () -> "dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
        properties.add("app.identity.google-client-ids", () -> "test-web-client-id");
        properties.add("app.identity.mail-from", () -> "test@example.com");
        properties.add("logging.level.root", () -> "WARN");
        properties.add("debug", () -> false);
        properties.add("app.workflow.recovery-enabled", () -> false);
    }
    @org.springframework.beans.factory.annotation.Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @org.junit.jupiter.api.Test void databaseRejectsSecondUnresolvedDispatchAndIdentityChanges(){
        bindingId=binding("MOVE_TO_POINT",2);Long id=run();executor.start(owner,id);
        var second=stepRepository.ordered(id).get(1).getMissionStepId();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("insert into step_dispatch(dispatch_id,mission_id,mission_step_id,robot_id,run_id,execution_step_id,status,request_data,created_at,deadline) select ?,mission_id,?,robot_id,run_id,'second-step',status,request_data,created_at,deadline from step_dispatch where dispatch_id=?",UUID.randomUUID().toString(),second,sent.dispatchId()))
            .hasMessageContaining("uq_robot_active_dispatch");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("update mission set execution_run_id=? where mission_id=?",UUID.randomUUID().toString(),id)).hasMessageContaining("Execution identity is immutable");
        executor.accept(result("SUCCEEDED"));executor.accept(result("SUCCEEDED"));
        org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("update step_dispatch set result_data='{}' where dispatch_id=?",sent.dispatchId())).hasMessageContaining("Terminal dispatch result is immutable");
    }
    @AfterAll
    static void cleanup() throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }
}
