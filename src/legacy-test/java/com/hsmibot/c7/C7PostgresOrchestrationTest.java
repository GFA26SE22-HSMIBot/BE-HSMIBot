package com.hsmibot.c7;

import com.hsmibot.support.PostgresMigrationCompatibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.nio.file.Path;
import java.util.UUID;
import static com.hsmibot.c7.C7Support.*;

/** Same production APIs/services as offline tests, but in a fresh retained schema of C41 only. */
@EnabledIfEnvironmentVariable(named="C7_CONFIG",matches=".+")
class C7PostgresOrchestrationTest extends C7OrchestrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry) throws Exception {
        var cfg=new Config(Path.of(System.getenv("C7_CONFIG")));inspect(cfg);
        String schema="mqtt_c7_"+UUID.randomUUID().toString().replace("-","");
        try(var c=connect(cfg);var s=c.createStatement()){s.execute("CREATE SCHEMA "+schema);}
        String user=cfg.db.getProperty("DB_USERNAME"),password=cfg.db.getProperty("DB_PASSWORD");
        PostgresMigrationCompatibility.prepare(URL,user,password,schema);
        Flyway.configure().dataSource(URL,user,password).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").cleanDisabled(true).load().migrate();
        registry.add("spring.datasource.url",()->URL);registry.add("spring.datasource.username",()->user);registry.add("spring.datasource.password",()->password);
        registry.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");registry.add("spring.datasource.hikari.connection-init-sql",()->"SET search_path TO "+schema);
        registry.add("spring.jpa.database-platform",()->"org.hibernate.dialect.PostgreSQLDialect");registry.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        registry.add("spring.jpa.properties.hibernate.default_schema",()->schema);
    }
}
