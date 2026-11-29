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
import com.hsmibot.voice.api.VoiceCommandDtos;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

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

    public VoiceCommandService(HouseAccess access, AccountRepository accounts, HouseRepository houses, MapRepository maps,
                               EndpointRepository endpoints, ZoneRepository zones) {
        this.access = access;
        this.accounts = accounts;
        this.houses = houses;
        this.maps = maps;
        this.endpoints = endpoints;
        this.zones = zones;
    }

    @Transactional(readOnly = true)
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
        String normalized = normalize(transcript);
        String intent = intent(normalized);
        if (intent == null) {
            return response("REJECTED", null, null,
                    "Chưa nhận ra loại lệnh được hỗ trợ. Hãy thử tuần tra, kiểm tra, đi đến hoặc về trạm sạc.", List.of());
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
            return response("ACCEPTED", intent, view(selected),
                    "Đã nhận dạng lệnh và vị trí. Lệnh chưa được gửi xuống Robot.", List.of());
        }

        List<Target> matches = targets.stream().filter(t -> normalized.contains(normalize(t.name()))).toList();
        if (matches.size() == 1) {
            return response("ACCEPTED", intent, view(matches.get(0)),
                    "Đã nhận dạng lệnh và vị trí. Lệnh chưa được gửi xuống Robot.", List.of());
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
                .forEach(e -> result.add(new Target("ENDPOINT", e.getEndpointId(), e.getEndpointName())));
        zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(z -> "ACTIVE".equals(z.getStatus()))
                .forEach(z -> result.add(new Target("ZONE", z.getZoneId(), z.getZoneName())));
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
        return new VoiceCommandDtos.Response(status, intent, target, message, options, NOT_DISPATCHED);
    }

    private String intent(String text) {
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

    private String normalize(String value) {
        String ascii = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        ascii = ascii.replace('đ', 'd').replaceAll("[^a-z0-9]+", " ").trim();
        return (" " + ascii + " ")
                .replaceAll("\\bso\\s+mot\\b", "1")
                .replaceAll("\\bphong ngu mot\\b", "phong ngu 1")
                .replaceAll("\\bso\\s+hai\\b", "2")
                .replaceAll("\\bphong ngu hai\\b", "phong ngu 2")
                .replaceAll("\\bso\\s+(?=\\d)", "")
                .replaceAll("\\bphong ngu thu\\s+(\\d+)\\b", "phong ngu $1")
                .replaceAll("\\bthu\\s+hai\\b", "2")
                .trim();
    }

    private record Target(String type, Long id, String name) {}
}
