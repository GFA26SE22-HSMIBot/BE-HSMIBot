package com.hsmibot.mission.execution;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;

/** Records a Mission Event and distributes it as an in-app Alert to the House's eligible members. */
@Component @RequiredArgsConstructor
public class PushAlertHandler implements BackendStepHandler {
    private static final Set<String> KEYS = Set.of("schemaVersion", "alertType", "severity", "message", "title", "recipientScope", "evidenceFrom");
    private final MissionEventRepository events;
    private final AlertDistributionService alerts;
    private final JsonMapper json;
    private final Clock clock;
    public String type() { return "NOTIFY"; }
    public String action() { return "PUSH_ALERT"; }
    public List<String> validate(StepView step, List<StepView> sequence) {
        var problems = StepChecks.common(step); var c = StepChecks.config(step); StepChecks.allowed(c, KEYS, problems);
        StepChecks.code(c, "alertType", problems); StepChecks.severity(c, problems);
        StepChecks.text(c, "message", 1000, true, problems); StepChecks.text(c, "title", 255, false, problems);
        if (c.containsKey("recipientScope") && !"HOUSE_MEMBERS".equals(c.get("recipientScope"))) problems.add("recipientScope chỉ hỗ trợ HOUSE_MEMBERS.");
        if (c.containsKey("evidenceFrom") && !(c.get("evidenceFrom") instanceof String s && !s.isBlank())) problems.add("evidenceFrom phải là chuỗi không rỗng.");
        return problems;
    }
    public Outcome execute(MissionStep step, StepView view, MissionContext context) {
        var c = StepChecks.config(view); String key = "mission-step:" + step.getMissionStepId() + ":alert";
        var event = events.findByIdempotencyKey(key).orElseGet(() -> events.save(StepChecks.event(step, (String) c.get("alertType"), (String) c.get("severity"),
            (String) c.get("title"), (String) c.get("message"), key, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))));
        List<Long> evidenceMediaIds = extractEvidenceMediaIds(view, context);
        var sent = alerts.distributeMissionEvent(event, evidenceMediaIds);
        return Outcome.success(json.createObjectNode().put("action", "PUSH_ALERT").put("alert_id", sent.alertId())
            .put("mission_event_id", event.getMissionEventId()).put("recipients", sent.recipientCount()).toString());
    }

    private List<Long> extractEvidenceMediaIds(StepView view, MissionContext context) {
        if (context == null || context.entries() == null) return List.of();
        var c = StepChecks.config(view);
        if (c.containsKey("evidenceFrom")) {
            String ref = String.valueOf(c.get("evidenceFrom"));
            return context.resolve(ref).map(this::extractMediaIdsFromNode).orElse(List.of());
        }
        var entries = context.entries();
        for (int i = entries.size() - 1; i >= 0; i--) {
            var out = entries.get(i).output();
            List<Long> ids = extractMediaIdsFromNode(out);
            if (!ids.isEmpty()) return ids;
        }
        return List.of();
    }

    private List<Long> extractMediaIdsFromNode(JsonNode node) {
        if (node == null || node.isMissingNode()) return List.of();
        List<Long> ids = new ArrayList<>();
        var mediaArray = node.path("evidence").path("media");
        if (mediaArray.isArray()) {
            for (var item : mediaArray) {
                if (item.has("media_id")) ids.add(item.path("media_id").asLong());
                else if (item.has("mediaId")) ids.add(item.path("mediaId").asLong());
            }
        }
        if (ids.isEmpty() && node.isArray()) {
            for (var item : node) {
                if (item.has("media_id")) ids.add(item.path("media_id").asLong());
                else if (item.has("mediaId")) ids.add(item.path("mediaId").asLong());
                else if (item.isNumber()) ids.add(item.asLong());
            }
        }
        if (ids.isEmpty()) {
            if (node.has("media_id")) ids.add(node.path("media_id").asLong());
            else if (node.has("mediaId")) ids.add(node.path("mediaId").asLong());
        }
        return ids;
    }
}
