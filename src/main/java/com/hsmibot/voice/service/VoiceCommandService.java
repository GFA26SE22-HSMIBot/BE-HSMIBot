package com.hsmibot.voice.service;

import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.voice.api.VoiceCommandDtos;
import com.hsmibot.workflow.dto.WorkflowDtos;
import com.hsmibot.workflow.service.WorkflowService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class VoiceCommandService {
    private static final String NOT_DISPATCHED = "NOT_DISPATCHED";
    private final HouseAccess access;
    private final AccountRepository accounts;
    private final HouseRepository houses;
    private final MapRepository maps;
    private final EndpointRepository endpoints;
    private final ZoneRepository zones;
    private final MissionService missions;
    private final WorkflowService workflows;
    private final HousePolicyService policies;

    public VoiceCommandService(HouseAccess access, AccountRepository accounts, HouseRepository houses, MapRepository maps,
                               EndpointRepository endpoints, ZoneRepository zones, MissionService missions,
                               WorkflowService workflows) {
        this(access, accounts, houses, maps, endpoints, zones, missions, workflows, null);
    }

    @Autowired
    public VoiceCommandService(HouseAccess access, AccountRepository accounts, HouseRepository houses, MapRepository maps,
                               EndpointRepository endpoints, ZoneRepository zones, MissionService missions,
                               WorkflowService workflows, HousePolicyService policies) {
        this.access = access;
        this.accounts = accounts;
        this.houses = houses;
        this.maps = maps;
        this.endpoints = endpoints;
        this.zones = zones;
        this.missions = missions;
        this.workflows = workflows;
        this.policies = policies;
    }

    @Transactional(readOnly = true)
    public VoiceCommandDtos.Activity activity(Long accountId, Long houseId, Long robotId) {
        // This lookup checks ROBOT_COMMAND and the robot's house. A greeting never sends a command.
        var current = missions.activeVoiceMission(accountId, houseId, robotId);
        boolean visible = current.isPresent() && policies.hasPermission(accountId, houseId, HousePolicyService.Permission.HISTORY);
        return new VoiceCommandDtos.Activity(current.isPresent(), visible ? current.get() : null);
    }

    @Transactional
    public VoiceCommandDtos.Response analyze(Long accountId, Long houseId, VoiceCommandDtos.Request request) {
        VoiceCommandDtos.Response result = analyzeInternal(accountId, houseId, request);
        String correlationId = request.correlationId() == null || request.correlationId().isBlank()
                ? java.util.UUID.randomUUID().toString() : request.correlationId();
        return new VoiceCommandDtos.Response(result.status(), result.intent(), result.resolvedTarget(), result.message(),
                result.options(), result.executionState(), result.missionId(), result.missionStatus(), result.speechText(),
                result.stage(), correlationId, nextAction(result.stage()), result.activeMission());
    }

    private String nextAction(String stage) {
        return switch (stage) {
            case "NEEDS_CLARIFICATION" -> "CHOOSE_OPTION";
            case "NEEDS_CANCELLATION_CONFIRMATION" -> "CONFIRM_OR_DECLINE_CANCELLATION";
            case "CANCELLATION_PENDING" -> "WAIT_FOR_CANCELLATION";
            case "CANCELLATION_DECLINED" -> "KEEP_CURRENT_MISSION";
            case "AWAITING_CONFIRMATION", "AWAITING_CANCELLATION_CONFIRMATION" -> "CONFIRM_OR_DECLINE";
            case "LOCALIZING", "CANCELLING", "EXECUTING" -> "WAIT";
            case "FAILED", "LOCALIZATION_REJECTED", "CANCELLATION_FAILED" -> "REVIEW_AND_RETRY";
            case "COMPLETED", "CANCELLATION_CONFIRMED" -> "NONE";
            default -> "CONTINUE";
        };
    }

    @Transactional
    private VoiceCommandDtos.Response analyzeInternal(Long accountId, Long houseId, VoiceCommandDtos.Request request) {
        var account = accounts.findById(accountId).orElseThrow(() -> error(401, "UNAUTHORIZED", "Vui lòng đăng nhập lại."));
        AuthService.requireEligible(account);
        if (account.getSystemRole() != SystemRole.ADMIN) {
            if (policies != null) {
                policies.require(accountId, houseId, HousePolicyService.Permission.ROBOT_COMMAND);
            } else {
                access.owner(accountId, houseId);
            }
        } else {
            House house = houses.findById(houseId).orElseThrow(() -> error(404, "HOUSE_NOT_FOUND", "Không tìm thấy nhà."));
            if (!"ACTIVE".equals(house.getStatus())) throw error(403, "HOUSE_ACCESS_DENIED", "Nhà không hoạt động.");
        }
        String transcript = request.transcript().trim();
        String normalized = VoiceLocationNormalizer.normalize(transcript);
        String intent = intent(normalized);
        if (intent == null) {
            return response("REJECTED", null, null,
                    "Chưa nhận ra loại lệnh được hỗ trợ. Hãy thử tuần tra, kiểm tra, đi đến hoặc về trạm sạc.", List.of());
        }

        if ("SPEAK_TEXT".equals(intent)) return speakText(accountId, houseId, request);
        if (request.workflowId() != null && request.robotId() == null) {
            throw error(400, "VOICE_MISSION_CONTEXT_REQUIRED", "Khi dùng quy trình có sẵn, bạn cần chọn Robot.");
        }

        RobotMap activeMap = activeMap(houseId);
        List<Target> targets = targets(activeMap.getMapId());
        if ("RETURN_TO_DOCK".equals(intent) || "RETURN_TO_WAIT".equals(intent)) {
            String requiredKey = "RETURN_TO_WAIT".equals(intent) ? "EP_WAIT" : "EP_DOCK";
            Target destination = targets.stream().filter(t -> "ENDPOINT".equals(t.type()) && requiredKey.equalsIgnoreCase(t.key())).findFirst().orElse(null);
            if (destination == null) return response("REJECTED", intent, null,
                    "Bản đồ đang dùng chưa có điểm đến " + requiredKey + " đang hoạt động. Chưa gửi lệnh tới Robot.", List.of());
            Endpoint endpoint = endpoints.findByMapMapIdAndEndpointKey(activeMap.getMapId(), requiredKey)
                    .filter(e -> "ACTIVE".equals(e.getStatus())).orElse(null);
            if (endpoint == null || !Set.of("CHARGER", "PARK").contains(endpoint.getEndpointType()))
                return response("REJECTED", intent, view(destination),
                        "Điểm " + requiredKey + " phải là endpoint CHARGER hoặc PARK đang hoạt động. Chưa gửi lệnh tới Robot.", List.of());
            return continueWithTarget(accountId, houseId, request, intent, destination, activeMap, targets);
        }
        List<String> selectedIds = request.selectedOptionIds();
        if (selectedIds != null && !selectedIds.isEmpty()) {
            if (selectedIds.size() > 12 || selectedIds.stream().distinct().count() != selectedIds.size()) {
                return response("NEEDS_CLARIFICATION", intent, null,
                        "Vui lòng chọn tối đa 12 vị trí khác nhau.", options(targets));
            }
            List<Target> selectedTargets = selectedIds.stream().map(id -> selectedTarget(id, targets)).toList();
            if (selectedTargets.stream().anyMatch(java.util.Objects::isNull)) {
                return response("NEEDS_CLARIFICATION", intent, null,
                        "Một số lựa chọn không còn hợp lệ trên bản đồ đang dùng. Vui lòng chọn lại.", options(targets));
            }
            return continueWithTargets(accountId, houseId, request, intent, selectedTargets, activeMap, targets);
        }
        Target selected = selectedTarget(request.selectedOptionId(), targets);
        if (request.selectedOptionId() != null && selected == null) {
            return response("NEEDS_CLARIFICATION", intent, null,
                    "Lựa chọn không còn hợp lệ trên bản đồ đang dùng. Vui lòng chọn lại vị trí.", options(targets));
        }
        if (selected != null) {
            return continueWithTarget(accountId, houseId, request, intent, selected, activeMap, targets);
        }

        List<Target> matches = targets.stream()
                .filter(t -> VoiceLocationNormalizer.containsLocation(normalized, t.name())
                        || VoiceLocationNormalizer.containsLocation(normalized, t.key()))
                .toList();
        // Patrol commands target a Zone, not every Endpoint inside that Zone. Prefer
        // the dynamically configured Zone when the spoken room name matches both.
        if (matches.stream().anyMatch(t -> "ZONE".equals(t.type()))) {
            matches = matches.stream().filter(t -> "ZONE".equals(t.type())).toList();
        }
        boolean genericBedroom = VoiceLocationNormalizer.isGenericBedroom(normalized);
        List<Target> bedroomTargets = genericBedroom ? targets.stream()
                .filter(t -> "ENDPOINT".equals(t.type()) && (VoiceLocationNormalizer.isBedroomTarget(t.name())
                        || VoiceLocationNormalizer.isBedroomTarget(t.key()))
                )
                .toList() : List.of();
        if (bedroomTargets.size() > 1) {
            return response("NEEDS_CLARIFICATION", intent, null,
                    "Có nhiều vị trí phù hợp. Hãy chọn Phòng ngủ 1 hoặc Phòng ngủ 2 để tiếp tục.",
                    bedroomTargets.stream().map(t -> new VoiceCommandDtos.Option(
                            optionId(t), t.name(), t.type())).toList());
        }
        if (matches.size() == 1) {
            return continueWithTarget(accountId, houseId, request, intent, matches.get(0), activeMap, targets);
        }
        List<Target> choices = matches.size() > 1 ? matches
                : !bedroomTargets.isEmpty() ? bedroomTargets : similarTargets(normalized, intent, targets);
        if (choices.size() == 1) {
            return continueWithTarget(accountId, houseId, request, intent, choices.get(0), activeMap, targets);
        }
        boolean ambiguous = choices.size() > 1;
        String message = choices.isEmpty()
                ? "Chưa có vị trí hoạt động trên bản đồ của nhà này. Hãy cấu hình endpoint hoặc zone trước."
                : ambiguous
                    ? "Có nhiều vị trí phù hợp. Hãy chọn một vị trí để tiếp tục."
                    : "Chưa xác định được vị trí. Hãy chọn một vị trí trên bản đồ đang dùng.";
        return response("NEEDS_CLARIFICATION", intent, null, message, options(choices));
    }

    private List<Target> similarTargets(String normalized, String intent, List<Target> targets) {
        List<String> queryTokens = java.util.Arrays.stream(normalized.split("\\s+"))
                .filter(token -> token.length() >= 2)
                .filter(token -> !List.of("hay", "robot", "tuan", "tra", "kiem", "sat", "di", "den", "toi", "inspect", "check", "go", "to", "patrol").contains(token))
                .toList();
        if (queryTokens.isEmpty()) return List.of();

        List<Target> compatible = targets.stream().filter(target -> switch (intent) {
            case "PATROL_LOCATION" -> "ZONE".equals(target.type()) || "ENDPOINT".equals(target.type());
            case "INSPECT_LOCATION", "GO_TO_LOCATION" -> "ENDPOINT".equals(target.type()) || "ZONE".equals(target.type());
            default -> false;
        }).toList();
        record Ranked(Target target, int distance) {}
        List<Ranked> ranked = new ArrayList<>();
        for (Target target : compatible) {
            String normalizedTarget = VoiceLocationNormalizer.normalize(target.name() + " " + target.key());
            List<String> candidateTokens = new ArrayList<>(java.util.Arrays.stream(normalizedTarget.split("\\s+"))
                    .filter(token -> token.length() >= 2).distinct().toList());
            candidateTokens.addAll(candidateTokens.stream().filter(token -> token.matches("[a-z]+\\d+"))
                    .map(token -> token.replaceAll("\\d+$", "")).toList());
            int best = Integer.MAX_VALUE;
            for (String query : queryTokens) for (String candidate : candidateTokens) {
                int distance = candidate.contains(query) || query.contains(candidate) ? 0 : editDistance(query, candidate);
                if (distance <= Math.max(1, query.length() / 3)) best = Math.min(best, distance);
            }
            if (best != Integer.MAX_VALUE) ranked.add(new Ranked(target, best));
        }
        if (ranked.isEmpty()) return List.of();
        int bestDistance = ranked.stream().mapToInt(Ranked::distance).min().orElseThrow();
        return ranked.stream().filter(candidate -> candidate.distance() == bestDistance)
                .limit(5).map(Ranked::target).toList();
    }

    private int editDistance(String left, String right) {
        int[] previous = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) previous[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            int[] current = new int[right.length() + 1];
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1));
            }
            previous = current;
        }
        return previous[right.length()];
    }

    private RobotMap activeMap(Long houseId) {
        House house = houses.findById(houseId).orElseThrow(() -> error(404, "HOUSE_NOT_FOUND", "Không tìm thấy nhà."));
        if (house.getActiveMapId() == null) throw error(409, "ACTIVE_MAP_NOT_SET", "Nhà chưa có bản đồ đang dùng.");
        RobotMap map = maps.findByMapIdAndHouseHouseId(house.getActiveMapId(), houseId)
                .orElseThrow(() -> error(409, "ACTIVE_MAP_NOT_SET", "Không tìm thấy bản đồ đang dùng của nhà."));
        if (!"READY".equals(map.getStatus())) throw error(409, "ROBOT_MAP_UNAVAILABLE", "Bản đồ đang dùng chưa sẵn sàng.");
        return map;
    }

    private List<Target> targets(Long mapId) {
        List<Target> result = new ArrayList<>();
        endpoints.findByMapMapIdOrderByEndpointId(mapId).stream()
                .filter(e -> "ACTIVE".equals(e.getStatus()))
                .forEach(e -> result.add(new Target("ENDPOINT", e.getEndpointId(), e.getEndpointName(), e.getEndpointKey(), e.getZoneId())));
        zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(z -> "ACTIVE".equals(z.getStatus()))
                .forEach(z -> result.add(new Target("ZONE", z.getZoneId(), z.getZoneName(), z.getZoneKey(), null)));
        return result.stream().filter(t -> t.name() != null && !t.name().isBlank()).toList();
    }

    private Target selectedTarget(String id, List<Target> targets) {
        if (id == null || id.isBlank()) return null;
        return targets.stream().filter(t -> optionId(t).equals(id)).findFirst().orElse(null);
    }

    private List<VoiceCommandDtos.Option> options(List<Target> targets) {
        java.util.LinkedHashMap<String, Target> ordered = new java.util.LinkedHashMap<>();
        for (Target t : targets) {
            if ("ENDPOINT".equals(t.type()) && t.zoneId() != null) {
                Zone zone = zones.findById(t.zoneId()).orElse(null);
                if (zone != null && "ACTIVE".equals(zone.getStatus())) {
                    Target parent = new Target("ZONE", zone.getZoneId(), zone.getZoneName(), zone.getZoneKey(), null);
                    ordered.putIfAbsent(optionId(parent), parent);
                }
            }
            ordered.putIfAbsent(optionId(t), t);
        }
        return ordered.values().stream().map(t -> {
            if ("ENDPOINT".equals(t.type()) && t.zoneId() != null) {
                Zone zone = zones.findById(t.zoneId()).orElse(null);
                if (zone != null) return new VoiceCommandDtos.Option(optionId(t), t.name(), t.type(),
                        "ZONE:" + zone.getZoneId(), zone.getZoneName());
            }
            return new VoiceCommandDtos.Option(optionId(t), t.name(), t.type());
        }).toList();
    }

    private VoiceCommandDtos.ResolvedTarget view(Target target) {
        return new VoiceCommandDtos.ResolvedTarget(optionId(target), target.name(), target.type());
    }

    private String optionId(Target t) { return t.type() + ":" + t.id(); }

    private VoiceCommandDtos.Response response(String status, String intent, VoiceCommandDtos.ResolvedTarget target,
                                               String message, List<VoiceCommandDtos.Option> options) {
        return new VoiceCommandDtos.Response(status, intent, target, message, options, NOT_DISPATCHED, null, null, null);
    }

    private VoiceCommandDtos.Request withRobotId(VoiceCommandDtos.Request request, Long robotId) {
        return new VoiceCommandDtos.Request(request.transcript(), request.confirmed(), request.selectedOptionId(),
                request.selectedOptionIds(), robotId, request.workflowId(), request.speechText(), request.prepareOnly(),
                request.correlationId(), request.cancelMissionId(), request.cancelConfirmed(), request.cancelDeclined());
    }

    private VoiceCommandDtos.Response withRobotId(VoiceCommandDtos.Response response, Long robotId) {
        return new VoiceCommandDtos.Response(response.status(), response.intent(), response.resolvedTarget(),
                response.message(), response.options(), response.executionState(), response.missionId(),
                response.missionStatus(), response.speechText(), response.stage(), response.correlationId(),
                response.nextAction(), response.activeMission(), robotId);
    }

    private VoiceCommandDtos.Response speakText(Long accountId, Long houseId, VoiceCommandDtos.Request request) {
        String content=request.speechText()==null?null:request.speechText().strip();
        if(content==null||content.isBlank()) {
            return new VoiceCommandDtos.Response("NEEDS_CLARIFICATION","SPEAK_TEXT",null,
                    "Nhập nội dung bạn muốn Robot đọc qua loa.",List.of(),NOT_DISPATCHED,null,null,null);
        }
        if(!request.confirmed()) {
            return new VoiceCommandDtos.Response("NEEDS_CONFIRMATION","SPEAK_TEXT",null,
                    "Kiểm tra nội dung bên dưới rồi xác nhận để Robot đọc qua loa.",List.of(),NOT_DISPATCHED,null,null,content);
        }
        if (request.prepareOnly() && request.robotId() == null) {
            var robotOptions = missions.voiceRobotOptions(houseId);
            if (robotOptions.isEmpty()) return response("REJECTED", "SPEAK_TEXT", null, "Nhà này chưa có Robot để thực hiện yêu cầu.", List.of());
            if (robotOptions.size() == 1) request = withRobotId(request, robotOptions.getFirst().id());
            else {
            return new VoiceCommandDtos.Response("NEEDS_CLARIFICATION", "SPEAK_TEXT", null,
                    "Chọn Robot để tiếp tục định vị.", robotOptions.stream()
                    .map(r -> new VoiceCommandDtos.Option("ROBOT:" + r.id(), r.label(), "ROBOT")).toList(),
                    NOT_DISPATCHED, null, null, content);
            }
        }
        VoiceCommandDtos.Response preflight = preflight(accountId, houseId, request, "SPEAK_TEXT", null, null);
        if (preflight != null) return preflight;
        var mission=missions.createVoiceTts(accountId,houseId,request.robotId(),content);
        return new VoiceCommandDtos.Response("ACCEPTED","SPEAK_TEXT",null,
                "Backend đã tạo Mission phát tiếng và chuyển cho Robot Executor. Trạng thái không xác nhận Robot đã phát xong.",
                List.of(),mission.status(),mission.id(),mission.status(),content);
    }

    private VoiceCommandDtos.Response continueWithTarget(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, Target target, RobotMap activeMap, List<Target> targets) {
        if (!"PATROL_LOCATION".equals(intent) && "ZONE".equals(target.type())) {
            var endpointsInZone = targets.stream().filter(t -> "ENDPOINT".equals(t.type()) && target.id().equals(t.zoneId())).toList();
            if (endpointsInZone.isEmpty()) return response("REJECTED", intent, view(target),
                    "Khu vực này chưa có điểm đến để Robot di chuyển tới.", List.of());
            return continueWithTargets(accountId, houseId, request, intent, endpointsInZone, activeMap, targets);
        }
        return accepted(accountId, houseId, request, intent, target, activeMap);
    }

    private VoiceCommandDtos.Response continueWithTargets(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, List<Target> selected, RobotMap activeMap, List<Target> allTargets) {
        java.util.LinkedHashMap<String, Target> executable = new java.util.LinkedHashMap<>();
        for (Target target : selected) {
            if ("PATROL_LOCATION".equals(intent)) {
                Target zone = "ZONE".equals(target.type()) ? target : allTargets.stream()
                        .filter(t -> "ZONE".equals(t.type()) && target.zoneId() != null && target.zoneId().equals(t.id()))
                        .findFirst().orElse(null);
                if (zone == null) return response("REJECTED", intent, view(target),
                        "Điểm đã chọn chưa thuộc khu vực tuần tra đang hoạt động.", List.of());
                executable.putIfAbsent(optionId(zone), zone);
            } else if ("ZONE".equals(target.type())) {
                allTargets.stream().filter(t -> "ENDPOINT".equals(t.type()) && target.id().equals(t.zoneId()))
                        .forEach(endpoint -> executable.putIfAbsent(optionId(endpoint), endpoint));
            } else {
                executable.putIfAbsent(optionId(target), target);
            }
        }
        if (executable.isEmpty()) return response("REJECTED", intent, null,
                "Khu vực đã chọn chưa có điểm đang hoạt động.", List.of());
        List<Target> resolved = List.copyOf(executable.values());
        if (resolved.size() > 12) return response("NEEDS_CLARIFICATION", intent, null,
                "Lựa chọn khu vực có hơn 12 điểm. Hãy chọn tối đa 12 điểm cụ thể.", options(resolved));
        if (request.workflowId() != null) {
            if (resolved.size() != 1) return response("REJECTED", intent, null,
                    "Quy trình có sẵn chỉ hỗ trợ một vị trí cho yêu cầu này.", List.of());
            return continueWithTarget(accountId, houseId, request, intent, resolved.getFirst(), activeMap, allTargets);
        }
        return acceptedMultiple(accountId, houseId, request, intent, resolved, activeMap);
    }

    private VoiceCommandDtos.Response acceptedMultiple(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, List<Target> targets, RobotMap activeMap) {
        var robotOptions = missions.voiceRobotOptions(houseId);
        if (request.robotId() == null && robotOptions.isEmpty())
            return response("REJECTED", intent, null, "Nhà này chưa có Robot để thực hiện nhiệm vụ.", List.of());
        if (request.robotId() == null && robotOptions.size() > 1)
            return new VoiceCommandDtos.Response("NEEDS_CLARIFICATION", intent, null,
                    "Hãy chọn Robot sẽ thực hiện lộ trình đã chọn.", robotOptions.stream()
                    .map(r -> new VoiceCommandDtos.Option("ROBOT:" + r.id(), r.label(), "ROBOT")).toList(),
                    NOT_DISPATCHED, null, null, null);
        if (request.robotId() == null && robotOptions.size() == 1) request = withRobotId(request, robotOptions.getFirst().id());
        VoiceCommandDtos.Response preflight = preflight(accountId, houseId, request, intent, targets.getFirst().name(), view(targets.getFirst()));
        if (preflight != null) return preflight;

        List<MissionService.VoiceMissionTarget> missionTargets = new ArrayList<>();
        for (Target target : targets) {
            if ("PATROL_LOCATION".equals(intent)) {
                Target zone = "ZONE".equals(target.type()) ? target : zones.findById(target.zoneId()).map(z ->
                        new Target("ZONE", z.getZoneId(), z.getZoneName(), z.getZoneKey(), null)).orElse(null);
                if (zone == null) return response("REJECTED", intent, view(target),
                        "Không tìm thấy khu vực tuần tra của điểm đã chọn.", List.of());
                missionTargets.add(new MissionService.VoiceMissionTarget(zone.name(), null, zone.key()));
            } else {
                if (!"ENDPOINT".equals(target.type())) return response("REJECTED", intent, view(target),
                        "Lộ trình di chuyển cần các điểm đến cụ thể.", List.of());
                missionTargets.add(new MissionService.VoiceMissionTarget(target.name(), target.key(), null));
            }
        }
        var mission = missions.createVoiceMission(accountId, houseId, request.robotId(), activeMap, intent, missionTargets);
        return new VoiceCommandDtos.Response("ACCEPTED", intent, null,
                "Đã tạo một quy trình và Mission gồm " + missionTargets.size() + " vị trí theo thứ tự đã chọn, rồi gửi Robot thực thi.",
                List.of(), mission.status(), mission.id(), mission.status(), null);
    }

    private VoiceCommandDtos.Response accepted(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, Target target, RobotMap activeMap) {
        if (request.workflowId() == null) {
            var robotOptions = missions.voiceRobotOptions(houseId);
            if (request.robotId() == null && robotOptions.isEmpty())
                return response("REJECTED", intent, view(target), "Nhà này chưa có Robot để thực hiện nhiệm vụ này.", List.of());
            if (request.robotId() == null && robotOptions.size() > 1)
                return new VoiceCommandDtos.Response("NEEDS_CLARIFICATION", intent, view(target),
                        "Hãy chọn Robot sẽ thực hiện yêu cầu này.", robotOptions.stream()
                        .map(r -> new VoiceCommandDtos.Option("ROBOT:" + r.id(), r.label(), "ROBOT")).toList(),
                        NOT_DISPATCHED, null, null, null);
            if (request.robotId() == null && robotOptions.size() == 1) request = withRobotId(request, robotOptions.getFirst().id());
            VoiceCommandDtos.Response preflight = preflight(accountId, houseId, request, intent, target.name(), view(target));
            if (preflight != null) return preflight;
            String zoneKey = null;
            if ("PATROL_LOCATION".equals(intent)) {
                if ("ZONE".equals(target.type())) zoneKey = target.key();
                else if (target.zoneId() != null) zoneKey = zones.findById(target.zoneId()).map(Zone::getZoneKey).orElse(null);
            }
            var mission = missions.createVoiceMission(accountId, houseId, request.robotId(), activeMap, intent,
                    target.name(), "ENDPOINT".equals(target.type()) ? target.key() : null, zoneKey);
            return new VoiceCommandDtos.Response("ACCEPTED", intent, view(target),
                    "Đã tự động tạo quy trình phù hợp, tạo nhiệm vụ và gửi yêu cầu thực thi đến Robot.",
                    List.of(), mission.status(), mission.id(), mission.status(), null);
        }
        var workflow = workflows.get(accountId, houseId, request.workflowId());
        if (!workflowMatches(intent, target, workflow)) {
            return response("REJECTED", intent, view(target),
                    "Quy trình đã chọn không có bước đang bật phù hợp với lệnh và vị trí này. Chưa tạo nhiệm vụ.", List.of());
        }
        VoiceCommandDtos.Response preflight = preflight(accountId, houseId, request, intent, target.name(), view(target));
        if (preflight != null) return preflight;
        String name = intentLabel(intent) + " " + target.name();
        var created = missions.create(accountId, houseId,
                new MissionDtos.Create(request.robotId(), name, "MANUAL", null, null, request.workflowId()));
        var started = missions.transition(accountId, created.id(), MissionStatus.RUNNING, null);
        return new VoiceCommandDtos.Response("ACCEPTED", intent, view(target),
                "Đã tạo nhiệm vụ và yêu cầu hệ thống bắt đầu thực thi. Phản hồi này chưa xác nhận Robot đã hoàn tất.",
                List.of(), started.status(), started.id(), started.status(), null);
    }

    private VoiceCommandDtos.Response readyForLocalization(String intent, String targetName) {
        return readyForLocalization(intent, targetName, null);
    }

    private VoiceCommandDtos.Response preflight(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, String targetName, VoiceCommandDtos.ResolvedTarget target) {
        if (!request.prepareOnly()) return null;
        if (request.cancelMissionId() != null) {
            var current = missions.getForControl(accountId, request.cancelMissionId());
            if (!houseId.equals(current.houseId()) || !java.util.Objects.equals(request.robotId(), current.robotId())) return response("CANCELLATION_FAILED", intent, target,
                    "Nhiệm vụ cần hủy không thuộc nhà này. Lệnh mới chưa được tiếp tục.", List.of());
            if (request.cancelDeclined()) return new VoiceCommandDtos.Response("CANCELLATION_DECLINED", intent, target,
                    "Đã giữ nguyên nhiệm vụ “" + current.name() + "”. Lệnh mới không được thực hiện.", List.of(),
                    "NOT_DISPATCHED", current.id(), current.status(), null, "CANCELLATION_DECLINED",
                    request.correlationId(), "KEEP_CURRENT_MISSION",
                    new VoiceCommandDtos.ActiveMission(current.id(), current.robotId(), current.name(), current.status()));
            if ("CANCELLED".equals(current.status())) return readyForLocalization(intent, targetName, target);
            if (!request.cancelConfirmed()) return cancellationConfirmation(intent, target, current);
            if ("COMPLETED".equals(current.status()) || "FAILED".equals(current.status()))
                return new VoiceCommandDtos.Response("CANCELLATION_FAILED", intent, target,
                        "Nhiệm vụ đã kết thúc với trạng thái " + current.status() + ". Lệnh mới chưa được tiếp tục.", List.of(),
                        "NOT_DISPATCHED", current.id(), current.status(), null, "CANCELLATION_FAILED",
                        request.correlationId(), "REVIEW_CURRENT_MISSION",
                        new VoiceCommandDtos.ActiveMission(current.id(), current.robotId(), current.name(), current.status()));
            MissionDtos.View updated = current;
            if (!"CANCEL_REQUESTED".equals(current.status())) {
                updated = missions.transition(accountId, current.id(), MissionStatus.CANCELLED, "Hủy để thực hiện lệnh mới từ hội thoại.");
            }
            if ("CANCELLED".equals(updated.status())) return readyForLocalization(intent, targetName, target);
            if ("CANCEL_REQUESTED".equals(updated.status())) {
                return new VoiceCommandDtos.Response("CANCELLATION_PENDING", intent, target,
                        "Đã gửi yêu cầu hủy nhiệm vụ “" + updated.name() + "”. Đang chờ Robot xác nhận đã dừng; lệnh mới chưa được chạy.",
                        List.of(), "NOT_DISPATCHED", updated.id(), updated.status(), null,
                        "CANCELLING", request.correlationId(), "WAIT_FOR_CANCELLATION",
                        new VoiceCommandDtos.ActiveMission(updated.id(), updated.robotId(), updated.name(), updated.status()));
            }
            return new VoiceCommandDtos.Response("CANCELLATION_FAILED", intent, target,
                    "Không thể hủy nhiệm vụ hiện tại (" + updated.status() + "). Lệnh mới chưa được chạy.",
                    List.of(), "NOT_DISPATCHED", updated.id(), updated.status(), null,
                    "CANCELLATION_FAILED", request.correlationId(), "REVIEW_CURRENT_MISSION",
                    new VoiceCommandDtos.ActiveMission(updated.id(), updated.robotId(), updated.name(), updated.status()));
        }
        var active = missions.activeVoiceMission(accountId, houseId, request.robotId());
        if (active.isPresent()) return cancellationConfirmation(intent, target, active.get());
        if (!request.confirmed()) {
            String destination = targetName == null ? "vị trí đã nhận diện" : targetName;
            return response("NEEDS_CONFIRMATION", intent, target,
                    "Tôi nhận diện lệnh " + intentLabel(intent) + " tại " + destination + ". Bạn xác nhận để tiếp tục?", List.of());
        }
        return withRobotId(readyForLocalization(intent, targetName, target), request.robotId());
    }

    private VoiceCommandDtos.Response cancellationConfirmation(String intent, VoiceCommandDtos.ResolvedTarget target,
            MissionDtos.View active) {
        return new VoiceCommandDtos.Response("NEEDS_CANCELLATION_CONFIRMATION", intent, target,
                "Robot đang thực hiện nhiệm vụ “" + active.name() + "”. Bạn có muốn hủy nhiệm vụ này để tiếp tục lệnh mới không?",
                List.of(), "NOT_DISPATCHED", null, null, null,
                "AWAITING_CANCELLATION_CONFIRMATION", null, "CONFIRM_OR_DECLINE_CANCELLATION",
                new VoiceCommandDtos.ActiveMission(active.id(), active.robotId(), active.name(), active.status()));
    }

    private VoiceCommandDtos.Response readyForLocalization(String intent, String targetName, VoiceCommandDtos.ResolvedTarget target) {
        return new VoiceCommandDtos.Response("READY_FOR_LOCALIZATION", intent, target,
                "Đã nhận diện yêu cầu" + (targetName == null ? "" : " đến " + targetName) + ". Bắt đầu tự xác định vị trí Robot trước khi tạo quy trình.",
                List.of(), NOT_DISPATCHED, null, null, null);
    }

    private boolean workflowMatches(String intent, Target target, WorkflowDtos.WorkflowView workflow) {
        String expectedAction;
        String expectedKey;
        if ("PATROL_LOCATION".equals(intent)) {
            expectedAction = "PATROL_ZONE";
            if ("ZONE".equals(target.type())) expectedKey = target.key();
            else if (target.zoneId() != null) {
                expectedKey = zones.findById(target.zoneId()).map(Zone::getZoneKey).orElse(null);
            } else expectedKey = null;
            if (expectedKey == null) return false;
        } else if ("INSPECT_LOCATION".equals(intent) || "GO_TO_LOCATION".equals(intent)) {
            expectedAction = "MOVE_TO_POINT";
            expectedKey = "ENDPOINT".equals(target.type()) ? target.key() : null;
            if (expectedKey == null) return false;
        } else if ("RETURN_TO_DOCK".equals(intent) || "RETURN_TO_WAIT".equals(intent)) {
            expectedAction = "DOCK";
            expectedKey = "ENDPOINT".equals(target.type()) ? target.key() : null;
            if (expectedKey == null) return false;
        } else return false;

        return workflow.tasks() != null && workflow.tasks().stream()
                .filter(task -> task.steps() != null)
                .flatMap(task -> task.steps().stream())
                .anyMatch(step -> step.status() == com.hsmibot.workflow.entity.DefinitionStatus.ENABLED
                        && expectedAction.equals(step.action())
                        && step.staticConfig() != null
                        && expectedKey.equals(step.staticConfig().get("PATROL_ZONE".equals(expectedAction) ? "zoneKey"
                                : "DOCK".equals(expectedAction) ? "dockEndpointKey" : "endpointKey")));
    }

    private String intentLabel(String intent) {
        return switch (intent) {
            case "PATROL_LOCATION" -> "Tuần tra";
            case "INSPECT_LOCATION" -> "Kiểm tra";
            case "GO_TO_LOCATION" -> "Đi đến";
            case "RETURN_TO_DOCK" -> "Về trạm sạc";
            case "RETURN_TO_WAIT" -> "Về điểm chờ";
            default -> "Voice Mission";
        };
    }

    private String intent(String text) {
        if (isSpeakerCommand(text)) return "SPEAK_TEXT";
        if (containsAny(text, "ve diem cho", "quay ve diem cho", "di ve diem cho", "ve wait", "return to wait")) return "RETURN_TO_WAIT";
        if (containsAny(text, "ve tram sac", "quay ve tram sac", "di ve tram sac", "ve dock", "return to dock")) return "RETURN_TO_DOCK";
        if (containsAny(text, "tuan tra", "canh gioi", "patrol")) return "PATROL_LOCATION";
        if (containsAny(text, "kiem tra", "kiem sat", "inspect", "check")) return "INSPECT_LOCATION";
        if (containsAny(text, "di den", "di toi", "den ", "toi ", "navigate to", "go to")) return "GO_TO_LOCATION";
        return null;
    }

    private boolean isSpeakerCommand(String text) {
        // Speech transcripts commonly prepend the polite Vietnamese imperative "hãy".
        // Strip only that leading particle before matching the command verb.
        String command = text.startsWith("hay ") ? text.substring("hay ".length()).stripLeading() : text;
        // "Phát hiện" is a common security phrase and must not be mistaken for TTS.
        if (command.startsWith("phat hien ") || command.equals("phat hien")) return false;
        return startsWithAny(command, "noi", "phat", "truyen", "doc", "speak", "say", "play audio")
                || containsAny(command, "noi qua loa", "noi cho toi nghe", "phat tieng", "phat am thanh",
                        "truyen tieng", "truyen am thanh", "doc qua loa", "play audio", "robot noi", "robot phat");
    }

    private boolean startsWithAny(String text, String... values) {
        for (String value : values) if (text.equals(value) || text.startsWith(value + " ")) return true;
        return false;
    }

    private boolean containsAny(String text, String... values) {
        for (String value : values) if (text.contains(value)) return true;
        return false;
    }

    private record Target(String type, Long id, String name, String key, Long zoneId) {}
}
