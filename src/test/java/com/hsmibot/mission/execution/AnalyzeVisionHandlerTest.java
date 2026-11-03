package com.hsmibot.mission.execution;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** onDetect evidence needs Backend face analysis; with FACE_ANALYSIS_ENABLED=false it must never reach the Robot. */
class AnalyzeVisionHandlerTest {
    final JsonMapper json = JsonMapper.builder().build();
    final MissionEventRepository events = mock(MissionEventRepository.class);
    final MediaRepository media = mock(MediaRepository.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC);
    static final Map<String, Object> ON_DETECT = Map.of("captureEvidence", true, "captureMode", "BEST_SHOT", "durationSeconds", 4, "maxImages", 3, "upload", true);

    AnalyzeVisionHandler handler(boolean analysisEnabled) { return new AnalyzeVisionHandler(events, media, json, clock, analysisEnabled); }
    static StepView step(Map<String, Object> config) {
        return new StepView(7L, "Có người?", "SENSE_AND_DETECT", "ANALYZE_VISION", null, 1, 15, 0, null, null, config, Map.of(), Map.of());
    }
    static StepView detect() { return step(Map.of("schemaVersion", 1, "mode", "PERSON_DETECTION", "minConfidence", 0.5, "onDetect", ON_DETECT)); }
    static StepView plain() { return step(Map.of("schemaVersion", 1, "mode", "PERSON_DETECTION", "minConfidence", 0.5)); }

    @Test void disabledAnalysisRejectsOnDetectAtStartAndAtDispatchBeforeReservingEvidence() {
        var h = handler(false);
        assertThatThrownBy(() -> h.command(null, detect())).as("Mission start resolves every robot command")
            .isInstanceOfSatisfying(ApiException.class, e -> {
                assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(e.code()).isEqualTo("FACE_ANALYSIS_DISABLED");
                assertThat(e.getMessage()).contains("Có người?").contains("onDetect");
            });
        assertThatThrownBy(() -> h.prepare(null, mock(MissionStep.class), detect())).as("a later dispatch, e.g. after a restart")
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("FACE_ANALYSIS_DISABLED"));
        verifyNoInteractions(events, media);
    }

    @Test void plainPersonDetectionIsUnchangedWhetherAnalysisIsEnabledOrNot() {
        var disabled = handler(false).command(null, plain());
        var enabled = handler(true).command(null, plain());
        assertThat(disabled).isEqualTo(enabled);
        assertThat(json.readTree(disabled.payload()).has("on_detect")).isFalse();
        assertThat(handler(false).prepare(null, mock(MissionStep.class), plain())).isEqualTo(disabled);
        verifyNoInteractions(events, media);
    }

    @Test void enabledAnalysisStillDispatchesOnDetectAndValidationStaysStatic() {
        var input = json.readTree(handler(true).command(null, detect()).payload());
        assertThat(input.path("on_detect").path("capture_mode").asText()).isEqualTo("BEST_SHOT");
        assertThat(input.path("on_detect").path("max_images").asInt()).isEqualTo(3);
        // Activation/validation is about the definition only; the deployment switch is enforced at execution admission.
        assertThat(handler(false).validate(detect(), List.of())).isEmpty();
        assertThat(handler(true).validate(detect(), List.of())).isEmpty();
    }
}
