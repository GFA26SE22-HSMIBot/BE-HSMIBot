package com.hsmibot.mapping.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.entity.Workflow;
import org.springframework.stereotype.Component;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Runtime map identity: everything that drives the Robot resolves on the House Active Map, and a workflow bound
 * to another Map, or a Robot reporting another map, is refused before anything is sent.
 */
@Component
public class ActiveMaps {
    private final HouseRepository houses;
    private final MapRepository maps;
    private final MapStorage storage;
    private final RobotTelemetryService telemetry;

    public ActiveMaps(HouseRepository houses, MapRepository maps, MapStorage storage, RobotTelemetryService telemetry) {
        this.houses = houses; this.maps = maps; this.storage = storage; this.telemetry = telemetry;
    }

    public Optional<RobotMap> find(Long houseId) {
        return houses.findById(houseId).map(h -> h.getActiveMapId()).flatMap(id -> maps.findByMapIdAndHouseHouseId(id, houseId));
    }

    /** The Active Map, READY; 409 ACTIVE_MAP_NOT_SET or ROBOT_MAP_UNAVAILABLE. */
    public RobotMap ready(Long houseId) {
        var map = find(houseId).orElseThrow(ActiveMaps::notSet);
        if (!"READY".equals(map.getStatus())) throw error(409, "ROBOT_MAP_UNAVAILABLE", "Map đang dùng của House không READY.");
        return map;
    }

    /**
     * The map a Mission's NAVIGATE steps resolve on: the Active Map, which must also be the workflow's Map. The hidden
     * Direct Goal workflow carries its map in each goal; an unbound legacy workflow resolves on the Active Map.
     */
    public RobotMap forMission(Mission m) {
        var active = ready(m.getRobot().getHouse().getHouseId());
        var bound = boundMapId(m);
        if (bound != null && !bound.equals(active.getMapId()))
            throw error(409, "WORKFLOW_MAP_NOT_ACTIVE", "Workflow dùng Map khác Map đang dùng của House; hãy kích hoạt Map của Workflow.");
        return active;
    }

    /** Mission admission: workflow Map and Robot-reported map must both be the Active Map when the Mission navigates or is bound. */
    public void requireMission(Mission m, boolean navigation) {
        if (!navigation && boundMapId(m) == null) return;
        requireRobotOn(m.getRobot().getRobotId(), forMission(m));
    }

    public static Long boundMapId(Mission m) {
        Workflow w = m.getWorkflow();
        return w == null || Workflow.hidden(w) || w.getMap() == null ? null : w.getMap().getMapId();
    }

    /**
     * 409 ROBOT_MAP_MISMATCH when live telemetry {@code mode} names another map, or another PGM hash when both hashes
     * are known. No live mode (older Robot, stale or null sample) is allowed, as before; the Robot checks again.
     */
    public void requireRobotOn(Long robotId, RobotMap active) {
        var mode = telemetry.liveMode(robotId);
        if (mode == null || mode.mode() == null) return;
        boolean name = !active.getRobotMapKey().equals(mode.activeMap());
        boolean hash = mode.activeMapSha256() != null && active.getImageSha256() != null && !mode.activeMapSha256().equals(active.getImageSha256());
        if (name || hash)
            throw error(409, "ROBOT_MAP_MISMATCH", "Robot đang dùng map khác Map đang dùng của House; hãy kích hoạt lại Map.");
    }

    /**
     * The stored PGM's SHA-256, computed once for a legacy row whose file is readable and kept on the entity (the
     * caller's transaction persists it). Null while the file cannot be read; never guessed.
     */
    public String imageSha256(RobotMap m) {
        if (m.getImageSha256() != null) return m.getImageSha256();
        try {
            m.setImageSha256(sha256(storage.read(m.getBundleKey(), "map.pgm")));
        } catch (ApiException unreadable) {
            return null;
        }
        return m.getImageSha256();
    }

    public static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static ApiException notSet() {
        return error(409, "ACTIVE_MAP_NOT_SET", "House chưa có Map đang dùng; hãy kích hoạt một Map.");
    }
}
