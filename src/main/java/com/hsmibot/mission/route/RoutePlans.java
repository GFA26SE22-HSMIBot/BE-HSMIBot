package com.hsmibot.mission.route;

import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.route.RoutePlan.Target;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Reads the Mission Route Plan frozen in {@code mission.route_plan}; a Mission without one resolves live (pre-V65). */
public final class RoutePlans {
    private RoutePlans() {}

    public static Optional<RoutePlan> of(JsonMapper json, Mission m) {
        return m.getRoutePlan() == null ? Optional.empty() : Optional.of(json.convertValue(m.getRoutePlan(), RoutePlan.class));
    }

    public static Map<String, Object> store(JsonMapper json, RoutePlan plan) {
        return json.convertValue(plan, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    /** The planned targets of one Workflow step in visit order; empty without a plan. */
    public static List<Target> targets(JsonMapper json, Mission m, Long workflowStepId) {
        return of(json, m).map(p -> p.targets().stream().filter(t -> Objects.equals(t.workflowStepId(), workflowStepId)).toList())
            .orElse(List.of());
    }

    /**
     * Coordinates are frozen at start, but an Endpoint removed or deactivated since then is never driven to:
     * its step fails when it is reached, as before the plan existed.
     */
    public static void requireStillActive(EndpointRepository endpoints, List<Target> targets) {
        for (var t : targets) {
            if (t.endpointId() == null) continue;
            if (endpoints.findById(t.endpointId()).filter(e -> "ACTIVE".equals(e.getStatus())).isEmpty())
                throw error(409, "WORKFLOW_ENDPOINT_NOT_FOUND", "Endpoint '" + t.endpointKey() + "' đã bị xóa hoặc ngừng dùng sau khi Mission bắt đầu.");
        }
    }

    /** {@code speed_zones} for the Robot input, or null when the plan carries none. */
    public static ArrayNode speedZones(JsonMapper json, Mission m) {
        var zones = of(json, m).map(MissionRoutePlanner::speedZones).orElse(List.of());
        return zones.isEmpty() ? null : json.valueToTree(zones);
    }
}
