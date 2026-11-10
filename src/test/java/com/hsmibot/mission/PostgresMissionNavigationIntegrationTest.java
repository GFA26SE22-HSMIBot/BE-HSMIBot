package com.hsmibot.mission;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;

/** Opt-in PostgreSQL run of MissionNavigationIntegrationTest: full Flyway chain and V45 triggers in a unique schema, dropped afterwards. */
@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresMissionNavigationIntegrationTest extends MissionNavigationIntegrationTest {
    private static final String SCHEMA = com.hsmibot.support.PostgresTestSchema.name("navigation_test");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws java.sql.SQLException {
        com.hsmibot.support.PostgresTestSchema.register(properties, SCHEMA);
    }
    @AfterAll
    static void cleanup() throws java.sql.SQLException { com.hsmibot.support.PostgresTestSchema.drop(SCHEMA); }
}
