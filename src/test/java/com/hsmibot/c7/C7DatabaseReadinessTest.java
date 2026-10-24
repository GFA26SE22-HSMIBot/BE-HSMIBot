package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.Path;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="C7_CONFIG",matches=".+")
class C7DatabaseReadinessTest {
    private Config config() throws Exception{return new Config(Path.of(System.getenv("C7_CONFIG")));}
    @Test void selectedDatabaseHasExactIsolatedIdentityAndCommittedMigrationInventory() throws Exception {
        var status=inspect(config());assertThat(status.path("database").asText()).isEqualTo(DB);assertThat(status.path("migrationVersion").asInt()).isEqualTo(39);
    }
    @Test void productionEntitiesValidateAgainstSelectedSchemaWithoutStartingBackend() throws Exception {
        var cfg=config();inspect(cfg);
        var factory=new org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(new org.springframework.jdbc.datasource.DriverManagerDataSource(URL,cfg.db.getProperty("DB_USERNAME"),cfg.db.getProperty("DB_PASSWORD")));
        factory.setPackagesToScan("com.hsmibot");
        factory.setJpaVendorAdapter(new org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(java.util.Map.of("hibernate.hbm2ddl.auto","validate","hibernate.physical_naming_strategy","org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"));
        try {factory.afterPropertiesSet();assertThat(factory.getObject()).isNotNull();}
        finally {factory.destroy();}
    }
    @Test void c7FixtureIsCompatibleWithRealPostgresqlAndRollsBackWithoutRuntimeRows() throws Exception {
        var cfg=config();requireEmptyRuntime(cfg);
        try(var c=connect(cfg)) {
            long accounts=count(c,"select count(*) from account");c.setAutoCommit(false);
            try {
                var f=fixtureInto(c);try(var s=c.createStatement()){s.execute("SET CONSTRAINTS ALL IMMEDIATE");}assertThat(f.owner()).isPositive();assertThat(f.robot()).isPositive();assertThat(f.workflow()).isPositive();
                assertThat(count(c,"select count(*) from workflow_run")).isZero();
            } finally {c.rollback();}
            assertThat(count(c,"select count(*) from account")).isEqualTo(accounts);
        }
    }
}
