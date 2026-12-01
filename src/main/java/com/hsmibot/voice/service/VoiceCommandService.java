package com.hsmibot.voice.service;

import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseAccess;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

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

    public VoiceCommandService(HouseAccess access, AccountRepository accounts, HouseRepository houses, MapRepository maps,
                               EndpointRepository endpoints, ZoneRepository zones, MissionService missions,
                               WorkflowService workflows) {
        this.access = access;
        this.accounts = accounts;
        this.houses = houses;
        this.maps = maps;
        this.endpoints = endpoints;
        this.zones = zones;
        this.missions = missions;
        this.workflows = workflows;
    }

    @Transactional
    public VoiceCommandDtos.Response analyze(Long accountId, Long houseId, VoiceCommandDtos.Request request) {
        var account = accounts.findById(accountId).orElseThrow(() -> error(401, "UNAUTHORIZED", "Vui lòng đăng nhập lại."));
        AuthService.requireEligible(account);
        if (account.getSystemRole() != SystemRole.ADMIN) {
            access.owner(accountId, houseId);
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
            throw error(400, "VOICE_MISSION_CONTEXT_REQUIRED", "When using an existing workflow, robotId is required.");
        }

        if ("RETURN_TO_DOCK".equals(intent)) {
            if (!request.confirmed()) {
                return response("NEEDS_CONFIRMATION", intent, null,
                        "Xác nhận yêu cầu đưa Robot về trạm sạc. Lệnh chưa được gửi xuống Robot.", List.of());
            }
            return response("ACCEPTED", intent, null,
                    "Đã xác nhận yêu cầu về trạm sạc. Bước hiện tại chỉ phân tích lệnh, chưa thực thi trên Robot.", List.of());
        }

        RobotMap activeMap = activeMap(houseId);
        List<Target> targets = targets(activeMap.getMapId());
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
        if (matches.size() == 1) {
            return continueWithTarget(accountId, houseId, request, intent, matches.get(0), activeMap, targets);
        }
        List<Target> choices = matches.size() > 1 ? matches : targets;
        String message = choices.isEmpty()
                ? "Chưa có vị trí hoạt động trên bản đồ của nhà này. Hãy cấu hình endpoint hoặc zone trước."
                : matches.size() > 1
                    ? "Có nhiều vị trí phù hợp. Hãy chọn một vị trí để tiếp tục."
                    : "Chưa xác định được vị trí. Hãy chọn một vị trí trên bản đồ đang dùng.";
        return response("NEEDS_CLARIFICATION", intent, null, message, options(choices));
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
        return targets.stream().limit(12).map(t -> new VoiceCommandDtos.Option(optionId(t), t.name(), t.type())).toList();
    }

    private VoiceCommandDtos.ResolvedTarget view(Target target) {
        return new VoiceCommandDtos.ResolvedTarget(optionId(target), target.name(), target.type());
    }

    private String optionId(Target t) { return t.type() + ":" + t.id(); }

    private VoiceCommandDtos.Response response(String status, String intent, VoiceCommandDtos.ResolvedTarget target,
                                               String message, List<VoiceCommandDtos.Option> options) {
        return new VoiceCommandDtos.Response(status, intent, target, message, options, NOT_DISPATCHED, null, null, null);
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
                    "Zone has no Endpoint the robot can navigate to.", List.of());
            return response("NEEDS_CLARIFICATION", intent, view(target),
                    "Choose a specific Endpoint in this Zone for navigation.", options(endpointsInZone));
        }
        return accepted(accountId, houseId, request, intent, target, activeMap);
    }

    private VoiceCommandDtos.Response accepted(Long accountId, Long houseId, VoiceCommandDtos.Request request,
            String intent, Target target, RobotMap activeMap) {
        if (request.workflowId() == null) {
            var robotOptions = missions.voiceRobotOptions(houseId);
            if (request.robotId() == null && robotOptions.isEmpty())
                return response("REJECTED", intent, view(target), "House has no Robot available for this Mission.", List.of());
            if (request.robotId() == null && robotOptions.size() > 1)
                return new VoiceCommandDtos.Response("NEEDS_CLARIFICATION", intent, view(target),
                        "Choose the Robot that should execute this request.", robotOptions.stream()
                        .map(r -> new VoiceCommandDtos.Option("ROBOT:" + r.id(), r.label(), "ROBOT")).toList(),
                        NOT_DISPATCHED, null, null, null);
            String zoneKey = null;
            if ("PATROL_LOCATION".equals(intent)) {
                if ("ZONE".equals(target.type())) zoneKey = target.key();
                else if (target.zoneId() != null) zoneKey = zones.findById(target.zoneId()).map(Zone::getZoneKey).orElse(null);
            }
            var mission = missions.createVoiceMission(accountId, houseId, request.robotId(), activeMap, intent,
                    target.name(), "ENDPOINT".equals(target.type()) ? target.key() : null, zoneKey);
            return new VoiceCommandDtos.Response("ACCEPTED", intent, view(target),
                    "Backend generated a matching Workflow, created a Mission, and handed it to the Robot Executor.",
                    List.of(), mission.status(), mission.id(), mission.status(), null);
        }
        var workflow = workflows.get(accountId, houseId, request.workflowId());
        if (!workflowMatches(intent, target, workflow)) {
            return response("REJECTED", intent, view(target),
                    "The selected Workflow has no enabled Step matching this command and location. No Mission was created.", List.of());
        }
        String name = intentLabel(intent) + " " + target.name();
        var created = missions.create(accountId, houseId,
                new MissionDtos.Create(request.robotId(), name, "MANUAL", null, null, request.workflowId()));
        var started = missions.transition(accountId, created.id(), MissionStatus.RUNNING, null);
        return new VoiceCommandDtos.Response("ACCEPTED", intent, view(target),
                "Backend created the Mission and asked MissionService to start it. The response does not confirm Robot completion.",
                List.of(), started.status(), started.id(), started.status(), null);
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
        } else return false;

        return workflow.tasks() != null && workflow.tasks().stream()
                .filter(task -> task.steps() != null)
                .flatMap(task -> task.steps().stream())
                .anyMatch(step -> step.status() == com.hsmibot.workflow.entity.DefinitionStatus.ENABLED
                        && expectedAction.equals(step.action())
                        && step.staticConfig() != null
                        && expectedKey.equals(step.staticConfig().get(
                                "PATROL_ZONE".equals(expectedAction) ? "zoneKey" : "endpointKey")));
    }

    private String intentLabel(String intent) {
        return switch (intent) {
            case "PATROL_LOCATION" -> "Tuần tra";
            case "INSPECT_LOCATION" -> "Kiểm tra";
            case "GO_TO_LOCATION" -> "Đi đến";
            default -> "Voice Mission";
        };
    }

    private String intent(String text) {
        if (containsAny(text, "phat tieng", "phat am thanh", "noi qua loa", "doc qua loa", "noi ", "doc ", "speak ", "say ")) return "SPEAK_TEXT";
        if (containsAny(text, "ve tram sac", "quay ve tram sac", "di ve tram sac", "ve dock", "return to dock")) return "RETURN_TO_DOCK";
        if (containsAny(text, "tuan tra", "canh gioi", "patrol")) return "PATROL_LOCATION";
        if (containsAny(text, "kiem tra", "kiem sat", "inspect", "check")) return "INSPECT_LOCATION";
        if (containsAny(text, "di den", "di toi", "den ", "toi ", "navigate to", "go to")) return "GO_TO_LOCATION";
        return null;
    }

    private boolean containsAny(String text, String... values) {
        for (String value : values) if (text.contains(value)) return true;
        return false;
    }

    private record Target(String type, Long id, String name, String key, Long zoneId) {}
}
