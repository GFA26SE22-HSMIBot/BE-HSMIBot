package com.hsmibot.mapping.studio;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.dto.MappingDtos.MapView;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.service.MapImportParser;
import com.hsmibot.mapping.service.MappingService;
import com.hsmibot.mapping.studio.MappingStudioDtos.*;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.navigation.NavigationDtos.LocalizationRequestView;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Mapping Studio: mode/map OPERATIONs through the shared localization request registry, Gateway preview
 * and saved-bundle ingest (memory only) and promoting a saved bundle to the House Map. Every OPERATION
 * outcome is reported later by telemetry {@code mode}; the Robot Mode Manager stays the authority.
 */
@Service
public class MappingStudioService {
    public static final Pattern MAP_NAME = Pattern.compile("[a-z][a-z0-9_]{2,47}");
    /** A full 2048 x 2048 raster plus its PGM header must fit. */
    public static final int PIXELS_MAX = 2048, BODY_LIMIT = PIXELS_MAX * PIXELS_MAX + 64;
    private static final List<String> BUSY = java.util.stream.Stream.concat(java.util.stream.Stream.of("QUEUED"),
            MissionExecutionService.EXECUTING.stream()).toList();
    private final HouseAccess access; private final RobotRepository robots; private final MissionRepository missions;
    private final TeleopService teleop; private final RobotModeGuard modes; private final RobotTelemetryService telemetry;
    private final LocalizationService operations; private final MappingPreviewStore store; private final MapRepository maps;
    private final MappingService mapping; private final MapImportParser parser; private final MqttSettings mqtt;
    private final JsonMapper json; private final Clock clock;

    public MappingStudioService(HouseAccess access, RobotRepository robots, MissionRepository missions, TeleopService teleop,
            RobotModeGuard modes, RobotTelemetryService telemetry, LocalizationService operations, MappingPreviewStore store,
            MapRepository maps, MappingService mapping, MapImportParser parser, MqttSettings mqtt, JsonMapper json, Clock clock) {
        this.access=access; this.robots=robots; this.missions=missions; this.teleop=teleop; this.modes=modes; this.telemetry=telemetry;
        this.operations=operations; this.store=store; this.maps=maps; this.mapping=mapping; this.parser=parser; this.mqtt=mqtt;
        this.json=json; this.clock=clock;
    }

    @Transactional(readOnly=true)
    public StatusView status(Long accountId, Long houseId, Long robotId) {
        access.member(accountId, houseId); robot(houseId, robotId);
        var mode = telemetry.latestMode(robotId);
        var preview = store.preview(robotId).map(p -> meta(p.meta())).orElse(null);
        var map = maps.findByHouseHouseId(houseId).map(m -> new HouseMapRef(m.getMapId(), m.getRobotMapKey(), m.getStatus())).orElse(null);
        boolean mismatch = mode != null && mode.live() && mode.activeMap() != null && map != null
                && "READY".equals(map.status()) && !mode.activeMap().equals(map.robotMapKey());
        return new StatusView(robotId, mode, preview, map, mismatch);
    }

    @Transactional(readOnly=true)
    public LocalizationRequestView start(Long accountId, Long houseId, Long robotId) {
        access.owner(accountId, houseId); robot(houseId, robotId);
        idle(robotId); modes.requireNavigation(robotId);
        return operations.publish(houseId, robotId, "START_MAPPING", json.createObjectNode());
    }
    @Transactional(readOnly=true)
    public LocalizationRequestView stop(Long accountId, Long houseId, Long robotId) {
        access.owner(accountId, houseId); robot(houseId, robotId);
        idle(robotId); modes.requireMapping(robotId);
        return operations.publish(houseId, robotId, "STOP_MAPPING", json.createObjectNode());
    }
    /** Teleop may be driving while mapping, so SAVE_MAP only needs the MAPPING mode. */
    @Transactional(readOnly=true)
    public LocalizationRequestView save(Long accountId, Long houseId, Long robotId, MapNameRequest req) {
        access.owner(accountId, houseId); robot(houseId, robotId);
        String name = name(req == null ? null : req.name());
        modes.requireMapping(robotId);
        return operations.publish(houseId, robotId, "SAVE_MAP", json.createObjectNode().put("name", name));
    }
    @Transactional(readOnly=true)
    public LocalizationRequestView apply(Long accountId, Long houseId, Long robotId, MapNameRequest req) {
        access.owner(accountId, houseId); robot(houseId, robotId);
        String name = name(req == null ? null : req.name());
        idle(robotId); modes.requireNavigation(robotId);
        var mode = modes.current(robotId);
        // The catalog in telemetry is capped at 32 names, so only a shorter list proves absence.
        if (mode != null && mode.mode() != null && mode.maps().size() < MqttContract.MODE_MAPS_MAX && !mode.maps().contains(name))
            throw error(409, "MAP_NOT_FOUND", "Robot không có map này trong danh mục.");
        return operations.publish(houseId, robotId, "APPLY_MAP", json.createObjectNode().put("name", name));
    }
    @Transactional(readOnly=true)
    public LocalizationRequestView rollback(Long accountId, Long houseId, Long robotId) {
        access.owner(accountId, houseId); robot(houseId, robotId);
        idle(robotId); modes.requireNavigation(robotId);
        var mode = modes.current(robotId);
        if (mode != null && mode.mode() != null && mode.previousMap() == null)
            throw error(409, "NO_PREVIOUS_MAP", "Robot không có map trước đó để rollback.");
        return operations.publish(houseId, robotId, "ROLLBACK_MAP", json.createObjectNode());
    }

    @Transactional(readOnly=true)
    public byte[] preview(Long accountId, Long houseId, Long robotId) {
        access.member(accountId, houseId); robot(houseId, robotId);
        return store.preview(robotId).map(MappingPreviewStore.Preview::png)
                .orElseThrow(() -> error(404, "MAPPING_PREVIEW_NOT_FOUND", "Chưa có ảnh xem trước Mapping."));
    }
    @Transactional(readOnly=true)
    public List<SavedMapView> savedMaps(Long accountId, Long houseId, Long robotId) {
        access.member(accountId, houseId); robot(houseId, robotId);
        return store.saved(robotId).stream().map(s -> new SavedMapView(s.name(), s.meta().width(), s.meta().height(),
                s.meta().resolution(), s.meta().originX(), s.meta().originY(), s.meta().receivedAt())).toList();
    }

    /**
     * Replaces the House Map with a saved bundle in one transaction: the existing delete rules decide whether
     * the old Map may go (their 409 is returned unchanged), then the existing importer stores the new one
     * with no Zones/Endpoints. The old bundle files are removed only after commit.
     */
    @Transactional
    public MapView promote(Long accountId, Long houseId, Long robotId, String rawName) {
        access.lock(houseId); access.owner(accountId, houseId);
        var robot = robot(houseId, robotId);
        String name = name(rawName);
        var bundle = store.saved(robotId, name).orElseThrow(() -> error(404, "SAVED_MAP_NOT_FOUND", "Không có bundle đã lưu với tên này."));
        for (var r : robots.findByHouseHouseIdOrderByRobotId(houseId))
            if (missions.existsByRobotRobotIdAndStatusIn(r.getRobotId(), BUSY))
                throw error(409, "ROBOT_BUSY", "House đang có Mission chờ hoặc đang chạy.");
        maps.findByHouseHouseId(houseId).ifPresent(old -> mapping.deleteMap(accountId, old.getMapId()));
        var view = mapping.importMap(accountId, houseId, name, bundle.pgm(), bundle.yaml().getBytes(StandardCharsets.UTF_8),
                ("map_id: " + name + "\nendpoints: {}\n").getBytes(StandardCharsets.UTF_8),
                ("map_id: " + name + "\nzones: {}\n").getBytes(StandardCharsets.UTF_8));
        // Same rule as Robot registration: a Robot without a Map is attached to the House READY Map.
        if (robot.getCurrentMap() == null) robot.setCurrentMap(maps.getReferenceById(view.mapId()));
        return view;
    }

    public record Upload(String sequence, String resolution, String originX, String originY, String width, String height) {}

    public void ingestPreview(Long robotId, Upload query, byte[] body) {
        gatewayRobot(robotId);
        var meta = meta(query);
        store.preview(robotId, meta, png(meta, body));
    }
    public void ingestSaved(Long robotId, String rawName, Upload query, byte[] body) {
        gatewayRobot(robotId);
        String name = name(rawName);
        var meta = meta(query);
        png(meta, body);
        store.saved(robotId, new MappingPreviewStore.Saved(name, meta, body.clone(), yaml(name, meta)));
    }

    /** map_server YAML for the uploaded raster; numbers are plain decimals so YAML never reads them as text. */
    static String yaml(String name, MappingPreviewStore.Meta m) {
        return "image: " + name + ".pgm\nmode: trinary\nresolution: " + plain(m.resolution())
                + "\norigin: [" + plain(m.originX()) + ", " + plain(m.originY()) + ", 0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n";
    }
    private static String plain(double v) {
        var s = BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
        return s.contains(".") ? s : s + ".0";
    }

    private void idle(Long robotId) {
        if (missions.existsByRobotRobotIdAndStatusIn(robotId, BUSY)) throw error(409, "ROBOT_BUSY", "Robot đang có Mission chờ hoặc đang chạy.");
        if (teleop.controlActive(robotId)) throw error(409, "TELEOP_ACTIVE", "Robot đang được điều khiển Teleop.");
    }
    private Robot robot(Long houseId, Long robotId) {
        return robots.findByRobotIdAndHouseHouseId(robotId, houseId).orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Robot không thuộc House."));
    }
    private void gatewayRobot(Long robotId) {
        if (robotId == null || !robotId.equals(mqtt.getRobotDatabaseId()))
            throw error(403, "GATEWAY_ROBOT_MISMATCH", "Robot không thuộc Gateway đã cấu hình.");
        if (!robots.existsById(robotId)) throw error(404, "ROBOT_NOT_FOUND", "Không tìm thấy Robot.");
    }
    private static String name(String name) {
        if (name == null || !MAP_NAME.matcher(name).matches())
            throw error(400, "MAP_NAME_INVALID", "Tên map cần khớp ^[a-z][a-z0-9_]{2,47}$.");
        return name;
    }
    private PreviewMeta meta(MappingPreviewStore.Meta m) {
        long age = Math.max(0, Duration.between(m.receivedAt(), clock.instant()).toMillis());
        return new PreviewMeta(m.sequence(), m.resolution(), m.originX(), m.originY(), m.width(), m.height(), m.receivedAt(), age);
    }
    private MappingPreviewStore.Meta meta(Upload q) {
        try {
            long sequence = Long.parseLong(q.sequence());
            double resolution = Double.parseDouble(q.resolution()), x = Double.parseDouble(q.originX()), y = Double.parseDouble(q.originY());
            int width = Integer.parseInt(q.width()), height = Integer.parseInt(q.height());
            if (sequence <= 0 || !(resolution > 0 && resolution <= 10) || !Double.isFinite(x) || !Double.isFinite(y)
                    || Math.abs(x) > 1000 || Math.abs(y) > 1000 || width < 1 || width > PIXELS_MAX || height < 1 || height > PIXELS_MAX)
                throw invalid();
            return new MappingPreviewStore.Meta(sequence, resolution, x, y, width, height, clock.instant());
        } catch (NumberFormatException | NullPointerException e) { throw invalid(); }
    }
    /** Binary P5 with an 8-bit maxval and the declared size only; converted to PNG once. */
    private byte[] png(MappingPreviewStore.Meta meta, byte[] body) {
        if (body == null || body.length == 0 || body.length > BODY_LIMIT) throw invalid();
        try {
            var header = parser.header(body);
            if (!"P5".equals(header.format()) || header.max() < 1 || header.max() > 255
                    || header.width() != meta.width() || header.height() != meta.height()) throw invalid();
            return parser.pgm(body).png();
        } catch (ApiException e) {
            if ("MAPPING_PREVIEW_INVALID".equals(e.code())) throw e;
            throw invalid();
        }
    }
    private static ApiException invalid() {
        return error(400, "MAPPING_PREVIEW_INVALID", "Ảnh PGM hoặc tham số preview không hợp lệ.");
    }
}
