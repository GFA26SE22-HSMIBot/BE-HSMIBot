package com.hsmibot.workflow;

import tools.jackson.databind.ObjectMapper;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.service.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StepActionValidatorTest {
    private final StepActionValidator validator = new StepActionValidator(new ObjectMapper(), new CapabilityRegistry());

    @Test void acceptsStandardNavigateAction() {
        assertEquals("endpoint-1", validator.validate("NAVIGATE", "MOVE_TO_POINT", "{\"endpoint_id\":\"endpoint-1\"}").get("endpoint_id").asText());
    }

    @Test void rejectsActionOutsideType() {
        ApiException ex = assertThrows(ApiException.class, () -> validator.validate("NAVIGATE", "PUSH_ALERT", "{}"));
        assertEquals("WORKFLOW_ACTION_UNSUPPORTED", ex.code());
    }

    @Test void rejectsArbitraryConditionExpression() {
        assertThrows(ApiException.class, () -> validator.validate("CONDITION", "CHECK_IF", "{\"expression\":\"java.lang.Runtime.getRuntime()\"}"));
    }

    @Test void validatesPatrolAndEnvironmentParams() {
        assertDoesNotThrow(() -> validator.validate("NAVIGATE", "PATROL_ZONE", "{\"zone_id\":\"ZONE_A\",\"path_pattern\":\"ZIGZAG\",\"coverage_required\":80,\"max_speed\":0.15}"));
        assertDoesNotThrow(() -> validator.validate("SENSE_AND_DETECT", "READ_ENVIRONMENT", "{\"sensors\":[\"SMOKE\"],\"duration_seconds\":2,\"sample_interval_ms\":500}"));
    }

    @Test void rejectsUnsafeActionBoundsAndUnknownSensors() {
        assertThrows(ApiException.class, () -> validator.validate("NAVIGATE", "PATROL_ZONE", "{\"zone_id\":\"ZONE_A\",\"path_pattern\":\"ZIGZAG\",\"coverage_required\":101}"));
        assertThrows(ApiException.class, () -> validator.validate("SENSE_AND_DETECT", "READ_ENVIRONMENT", "{\"sensors\":[\"UNKNOWN\"]}"));
        assertThrows(ApiException.class, () -> validator.validate("EXECUTE_ACTION", "CAPTURE_MEDIA", "{\"mode\":\"VIDEO\",\"duration_seconds\":61}"));
    }
}
