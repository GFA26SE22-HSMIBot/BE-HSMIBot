package com.hsmibot.workflow;

import com.hsmibot.mission.execution.StepHandlerRegistry;
import com.hsmibot.workflow.service.CapabilityRegistry;
import com.hsmibot.workflow.service.StepCapabilityRegistry;
import com.hsmibot.workflow.service.StepTypeCatalogService;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class StepTypeCatalogServiceTest {
    @Test
    void exposesAllStandardTypesAndActionSchemas() {
        var service = new StepTypeCatalogService(new StepCapabilityRegistry(new CapabilityRegistry(), new StepHandlerRegistry(List.of())));

        var catalog = service.list();

        assertThat(catalog).extracting(item -> item.stepType())
            .containsExactly("NAVIGATE", "SENSE_AND_DETECT", "EXECUTE_ACTION", "NOTIFY", "CONDITION", "COMMUNICATE");
        var patrol = service.get(" navigate ");
        var move = patrol.actions().stream().filter(item -> item.action().equals("MOVE_TO_POINT")).findFirst().orElseThrow();
        assertThat(move.fields()).extracting(field -> field.name()).containsExactly("endpointKey", "maxSpeed");
        assertThat(move.fields()).filteredOn(field -> field.name().equals("maxSpeed")).singleElement()
            .satisfies(field -> { assertThat(field.minimum()).isEqualTo(0.01); assertThat(field.maximum()).isEqualTo(0.25); });
        var action = patrol.actions().stream().filter(item -> item.action().equals("PATROL_ZONE")).findFirst().orElseThrow();
        assertThat(action.owner()).isEqualTo("ROBOT");
        assertThat(action.fields()).extracting(field -> field.name()).containsExactly("zoneKey", "maxSpeed", "sensors", "returnToStart", "dwellSeconds");
        assertThat(action.fields()).anySatisfy(field -> {
            assertThat(field.name()).isEqualTo("sensors");
            assertThat(field.allowedValues()).containsExactly("SMOKE", "TEMPERATURE", "HUMIDITY", "AIR_QUALITY");
        });
    }

    @Test
    void ownersComeFromOneRegistryAndNothingIsExecutableWithoutAHandler() {
        var registry = new StepCapabilityRegistry(new CapabilityRegistry(), new StepHandlerRegistry(List.of()));
        assertThat(registry.catalog()).hasSize(11).noneMatch(StepCapabilityRegistry.Capability::executable)
            .noneMatch(c -> c.action().equals("CAPTURE_MEDIA"));
        assertThat(registry.catalog()).filteredOn(c -> c.action().equals("CHECK_IF")).singleElement()
            .extracting(StepCapabilityRegistry.Capability::owner).isEqualTo("BACKEND");
        assertThat(registry.catalog()).filteredOn(c -> c.action().equals("WAIT")).singleElement()
            .extracting(StepCapabilityRegistry.Capability::owner).isEqualTo("ROBOT");
    }
}
