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
    @Test void reviewedHistoricalRuntimeIsFencedWithoutMutatingSelectedPublicSchema() throws Exception {
        requireEmptyRuntime(config());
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
}
