package com.hsmibot.workflow.service;

import com.hsmibot.workflow.domain.StepType;
import com.hsmibot.workflow.domain.StepAction;
import com.hsmibot.workflow.domain.ActionOwner;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class CapabilityRegistry {
    public static final String VERSION = "hsmibot-standard-v2";
    private final Map<StepType, List<StepAction>> capabilities = Map.of(
        StepType.NAVIGATE, List.of(StepAction.MOVE_TO_POINT, StepAction.PATROL_ZONE, StepAction.DOCK),
        StepType.SENSE_AND_DETECT, List.of(StepAction.ANALYZE_VISION, StepAction.READ_ENVIRONMENT),
        StepType.EXECUTE_ACTION, List.of(StepAction.PLAY_AUDIO),
        StepType.NOTIFY, List.of(StepAction.PUSH_ALERT, StepAction.LOG_EVENT),
        StepType.CONDITION, List.of(StepAction.CHECK_IF, StepAction.WAIT),
        StepType.COMMUNICATE, List.of(StepAction.RECEIVE_COMMAND));
    private final Map<StepAction, ActionOwner> owners = Map.ofEntries(
        Map.entry(StepAction.PUSH_ALERT, ActionOwner.BACKEND), Map.entry(StepAction.LOG_EVENT, ActionOwner.BACKEND),
        Map.entry(StepAction.CHECK_IF, ActionOwner.BACKEND), Map.entry(StepAction.WAIT, ActionOwner.ROBOT),
        Map.entry(StepAction.MOVE_TO_POINT, ActionOwner.ROBOT), Map.entry(StepAction.PATROL_ZONE, ActionOwner.ROBOT),
        Map.entry(StepAction.DOCK, ActionOwner.ROBOT), Map.entry(StepAction.ANALYZE_VISION, ActionOwner.ROBOT),
        Map.entry(StepAction.READ_ENVIRONMENT, ActionOwner.ROBOT), Map.entry(StepAction.CAPTURE_MEDIA, ActionOwner.ROBOT),
        Map.entry(StepAction.PLAY_AUDIO, ActionOwner.ROBOT), Map.entry(StepAction.RECEIVE_COMMAND, ActionOwner.ROBOT));
    public String version() { return VERSION; }
    /** Backward-compatible API shape for FE while keeping the registry enum-backed. */
    public Map<String, List<String>> all() { return capabilities.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(e -> e.getKey().name(), e -> e.getValue().stream().map(Enum::name).toList())); }
    public ActionOwner owner(String action) { var parsed = StepAction.parse(action); if (parsed == null) return null; return owners.get(parsed); }
    public boolean isBackendOwned(String action) { return owner(action) == ActionOwner.BACKEND; }
    public Map<String, String> owners() { return owners.entrySet().stream().filter(e->e.getKey()!=StepAction.CAPTURE_MEDIA).collect(java.util.stream.Collectors.toUnmodifiableMap(e -> e.getKey().name(), e -> e.getValue().name())); }
    public boolean supports(String type, String action) {
        if (type == null || action == null) return false;
        try { var stepType = StepType.valueOf(type.trim().toUpperCase(Locale.ROOT)); var stepAction = StepAction.parse(action); return stepAction != null && capabilities.getOrDefault(stepType, List.of()).contains(stepAction); }
        catch (IllegalArgumentException ignored) { return false; }
    }
}
