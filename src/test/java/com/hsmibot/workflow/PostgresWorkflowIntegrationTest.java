package com.hsmibot.workflow;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresWorkflowIntegrationTest extends WorkflowIntegrationTest {
    static final String SCHEMA = "workflow_test_" + UUID.randomUUID().toString().replace("-", "");

    static String env(String key, String fallback) {
        return System.getenv().getOrDefault(key, fallback);
    }

    static Connection connect() throws SQLException {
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
        properties.add("app.identity.otp-secret", () -> "dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
        properties.add("app.auth.cookie-secure", () -> false);
        properties.add("app.identity.mail-from", () -> "test@example.com");
        properties.add("app.mapping.cleanup-enabled", () -> false);
        properties.add("app.face.cleanup-enabled", () -> false);
        properties.add("logging.level.root", () -> "WARN");
        properties.add("debug", () -> false);
    }

    @Test
    void databaseEnforcesOnlyOneActiveVersionPerLineage() throws Exception {
        var first = validDraftForDatabaseTest();
        var active = service.activate(ownerId, houseId, first.workflowId());
        var draft = service.newVersion(ownerId, houseId, active.workflowId());

        try (var connection = connect(); var statement = connection.createStatement()) {
            connection.setSchema(SCHEMA);
            assertThatThrownBy(() -> statement.executeUpdate(
                "UPDATE workflow SET status='ACTIVE' WHERE workflow_id=" + draft.workflowId()))
                .isInstanceOf(SQLException.class);
        }
    }

    @Test
    void v9RejectsUnmappedLegacyWorkflowWithoutChangingIt() throws Exception {
        String schema = "workflow_legacy_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            connection.setSchema(schema);
            flyway(schema, "8").migrate();
            statement.execute("INSERT INTO workflow(workflow_name,status,is_template) VALUES ('Legacy','ACTIVE',false)");

            assertThatThrownBy(() -> flyway(schema, null).migrate())
                .hasMessageContaining("explicit house mapping");
            try (var rows = statement.executeQuery("SELECT workflow_name FROM workflow")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("Legacy");
            }
        } finally {
            try (var connection = connect(); var statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private com.hsmibot.workflow.dto.WorkflowDtos.WorkflowView validDraftForDatabaseTest() {
        var workflow = service.create(ownerId, houseId,
            new com.hsmibot.workflow.dto.WorkflowDtos.WorkflowWrite("DB constraint", null, "PATROL", false, java.util.Map.of()));
        var task = service.addTask(ownerId, houseId, workflow.workflowId(),
            new com.hsmibot.workflow.dto.WorkflowDtos.TaskWrite("Task", "NAVIGATION", null, true,
                com.hsmibot.workflow.entity.DefinitionStatus.ENABLED));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(),
            new com.hsmibot.workflow.dto.WorkflowDtos.StepWrite("Step", "NAVIGATE", "MOVE_TO_POINT", null,
                60, 1, 2, com.hsmibot.workflow.entity.DefinitionStatus.ENABLED,
                java.util.Map.of("schemaVersion", 1, "endpointKey", "EP_START"), java.util.Map.of(), java.util.Map.of()));
        return service.get(ownerId, houseId, workflow.workflowId());
    }

    private static Flyway flyway(String schema, String target) {
        var config = Flyway.configure()
            .dataSource(System.getenv("PG_AUTH_TEST_URL"), env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")), env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")))
            .schemas(schema).defaultSchema(schema);
        if (target != null) config.target(target);
        return config.load();
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }
}
