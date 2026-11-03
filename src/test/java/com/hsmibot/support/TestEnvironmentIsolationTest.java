package com.hsmibot.support;

import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.util.ClassUtils;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test JVMs never read a developer/production .env, so no test can inherit a live database, MQTT broker or
 * credential. Only the environment is prepared: no bean, datasource or MQTT client is created. Assertions name
 * property sources, never their values.
 */
class TestEnvironmentIsolationTest {
    @Configuration(proxyBeanMethods = false)
    static class NoBeans {}

    @Test
    void neitherSpringImportNorSpringDotenvLoadsDotenvFiles() {
        try (var context = new SpringApplicationBuilder(NoBeans.class).web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF).profiles("test").run()) {
            var environment = context.getEnvironment();
            var sources = environment.getPropertySources().stream().map(PropertySource::getName).toList();
            assertThat(sources).anyMatch(name -> name.contains("application-test.properties"))
                .noneMatch(name -> name.contains(".env") || name.equals("env"));
            assertThat(environment.getProperty("spring.datasource.url", "").startsWith("jdbc:h2:mem:"))
                .as("test datasource is in-memory H2").isTrue();
            assertThat(environment.getProperty("app.robot.mqtt.enabled")).isEqualTo("false");
        }
        assertThat(ClassUtils.isPresent("me.paulschwarz.springdotenv.DotenvPropertySource", null))
            .as("spring-dotenv is excluded from the test classpath").isFalse();
    }

    @Test
    void onlyDotenvFileImportsAreBlocked() {
        var resolver = new NoDotenvConfigDataLocationResolver();
        for (String blocked : new String[]{"optional:file:.env[.properties]", "file:.env", "optional:file:./.env"}) {
            assertThat(resolver.isResolvable(null, ConfigDataLocation.of(blocked))).as(blocked).isTrue();
            assertThat(resolver.resolve(null, ConfigDataLocation.of(blocked))).isEmpty();
        }
        for (String kept : new String[]{"optional:classpath:/", "optional:file:./config/", "file:.env.example",
                "classpath:.env", "optional:file:application.properties"}) {
            assertThat(resolver.isResolvable(null, ConfigDataLocation.of(kept))).as(kept).isFalse();
        }
    }
}
