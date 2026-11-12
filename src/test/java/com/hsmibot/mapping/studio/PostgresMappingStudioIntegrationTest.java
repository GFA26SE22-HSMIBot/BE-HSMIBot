package com.hsmibot.mapping.studio;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;

/** Opt-in PostgreSQL run of MappingStudioIntegrationTest: full Flyway chain in a unique schema, dropped afterwards. */
@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresMappingStudioIntegrationTest extends MappingStudioIntegrationTest {
    private static final String SCHEMA = com.hsmibot.support.PostgresTestSchema.name("mapping_studio_test");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws java.sql.SQLException {
        com.hsmibot.support.PostgresTestSchema.register(properties, SCHEMA);
    }
    @AfterAll
    static void cleanup() throws java.sql.SQLException { com.hsmibot.support.PostgresTestSchema.drop(SCHEMA); }
}
