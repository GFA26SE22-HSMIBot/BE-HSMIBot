package com.hsmibot.support;

import org.flywaydb.core.Flyway;

import java.sql.DriverManager;

/** Test-only preparation for the historical V18 index ordering. */
public final class PostgresMigrationCompatibility {
    private PostgresMigrationCompatibility() {}

    public static void prepare(String url, String user, String password, String schema) throws java.sql.SQLException {
        Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema)
                .locations("filesystem:src/main/resources/db/migration").target("17").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password);
             var statement = connection.createStatement()) {
            statement.execute("SET search_path TO \"" + schema + "\"");
            statement.execute("ALTER TABLE media ADD COLUMN IF NOT EXISTS alert_id bigint");
        }
    }
}
