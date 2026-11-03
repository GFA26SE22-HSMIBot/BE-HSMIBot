package com.hsmibot.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import java.util.concurrent.atomic.AtomicReference;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real Actuator/Security HTTP contract; DB contributor failure is injected, never a live DB. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ReadinessIntegrationTest.DatabaseHealth.class)
class ReadinessIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ApplicationContext context;
    @Autowired DatabaseHealth database;

    @Test void readinessIsPublicButContainsOnlyStatus() throws Exception {
        AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
            .andExpect(content().json("{\"status\":\"UP\"}"))
            .andExpect(jsonPath("$.components").doesNotExist()).andExpect(jsonPath("$.details").doesNotExist());
    }

    @Test void databaseDownMakesReadinessUnavailableWithoutLeakingDetails() throws Exception {
        AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        database.health.set(Health.down().withDetail("password", "fictitious-not-for-output").build());
        try {
            mvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json("{\"status\":\"DOWN\"}"))
                .andExpect(jsonPath("$.components").doesNotExist()).andExpect(jsonPath("$.details").doesNotExist());
        } finally { database.health.set(Health.up().build()); }
    }

    @Test void applicationMustFinishStartupBeforeReadinessPasses() throws Exception {
        AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
        try {
            mvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable());
        } finally { AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC); }
    }

    @Test void otherManagementRoutesAndWritesRemainProtected() throws Exception {
        for (String path : new String[]{"/actuator/health", "/actuator/env", "/actuator/health/liveness"})
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(post("/actuator/health/readiness")).andExpect(status().isUnauthorized());
    }

    @TestConfiguration
    static class DatabaseHealth {
        final AtomicReference<Health> health = new AtomicReference<>(Health.up().build());
        @Bean(name="dbHealthContributor") HealthIndicator dbHealthContributor() { return health::get; }
    }
}
