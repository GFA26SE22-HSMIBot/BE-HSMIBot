package com.hsmibot.mission.route;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.mission.route.RoutePlan.Target;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/** Reconstructs Endpoint confirmations from the frozen route and durable MissionStep results. */
@Component
public class MissionEndpointTracking {
    private final MissionStepRepository steps;
    private final JsonMapper json;

    public MissionEndpointTracking(MissionStepRepository steps, JsonMapper json) {
        this.steps = steps;
        this.json = json;
    }

    public record Confirmation(int stepIndex, Long endpointId, Long endpointZoneId,
                               String zoneName, Instant confirmedAt) {}

    public record State(Long missionId, Integer currentStepIndex, Long currentEndpointId,
                        Long lastCompletedEndpointId, Long currentZoneId, String currentZoneName,
                        Instant confirmedAt, List<Confirmation> zoneHistory) {}

    public record Capture(Long mapId, Confirmation confirmation) {}

    public Optional<Capture> atCapture(Mission mission, Instant at) {
        if (mission.getStartedAt() == null || at.isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC))
                || (mission.getCompletedAt() != null && at.isAfter(mission.getCompletedAt().toInstant(ZoneOffset.UTC)))) {
            return Optional.empty();
        }
        return RoutePlans.of(json, mission)
                .filter(plan -> Objects.equals(mission.getMissionId(), plan.missionId()) && !plan.targets().isEmpty())
                .flatMap(plan -> confirmations(plan, steps.ordered(mission.getMissionId())).reversed().stream()
                        .filter(entry -> !entry.confirmedAt().isAfter(at)
                                && !entry.confirmedAt().isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC)))
                        .findFirst().map(entry -> new Capture(plan.mapId(), entry)));
    }

    static Map<Long, List<Target>> targetsByStep(RoutePlan plan) {
        return plan.targets().stream().filter(target -> target.missionStepId() != null)
                .collect(Collectors.groupingBy(Target::missionStepId));
    }

    static List<Confirmation> confirmations(RoutePlan plan, List<MissionStep> ordered) {
        var targetsByStep = targetsByStep(plan);
        var names = plan.policies().stream().filter(policy -> policy.zoneId() != null && policy.zoneName() != null)
                .collect(Collectors.toMap(RoutePlan.Policy::zoneId, RoutePlan.Policy::zoneName, (first, next) -> first));
        var history = new ArrayList<Confirmation>();
        for (int i = 0; i < ordered.size(); i++) {
            var step = ordered.get(i);
            var targets = targetsByStep.get(step.getMissionStepId());
            if (!"COMPLETED".equals(step.getStatus()) || step.getCompletedAt() == null || targets == null) continue;
            // A patrol result confirms the final Endpoint (including an explicit return). It has no per-stop timestamp.
            var target = targets.getLast();
            var zoneId = target.endpointId() == null ? null : target.zoneId();
            history.add(new Confirmation(i + 1, target.endpointId(), zoneId, names.get(zoneId),
                    step.getCompletedAt().toInstant(ZoneOffset.UTC)));
        }
        history.sort(Comparator.comparing(Confirmation::confirmedAt).thenComparingInt(Confirmation::stepIndex));
        return history;
    }

    static State state(RoutePlan plan, List<MissionStep> ordered, Integer currentStepIndex, Long currentEndpointId) {
        var confirmations = confirmations(plan, ordered);
        var last = confirmations.isEmpty() ? null : confirmations.getLast();
        var lastEndpoint = confirmations.reversed().stream().map(Confirmation::endpointId)
                .filter(Objects::nonNull).findFirst().orElse(null);
        var changes = new ArrayList<Confirmation>();
        Long previousZone = null;
        for (var entry : confirmations) {
            if (!Objects.equals(previousZone, entry.endpointZoneId())) changes.add(entry);
            previousZone = entry.endpointZoneId();
        }
        return new State(plan.missionId(), currentStepIndex, currentEndpointId, lastEndpoint,
                last == null ? null : last.endpointZoneId(), last == null ? null : last.zoneName(),
                last == null || last.endpointZoneId() == null ? null : last.confirmedAt(), List.copyOf(changes));
    }
}
