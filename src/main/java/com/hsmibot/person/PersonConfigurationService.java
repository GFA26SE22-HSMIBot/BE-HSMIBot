package com.hsmibot.person;

import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;

import static com.hsmibot.house.service.HouseAccess.error;

/** Persist desired Person state; missing config is always OFF. */
@Service
public class PersonConfigurationService {
    private final HouseAccess access;
    private final RobotRepository robots;
    private final JdbcTemplate jdbc;

    public PersonConfigurationService(HouseAccess access, RobotRepository robots, JdbcTemplate jdbc) {
        this.access = access;
        this.robots = robots;
        this.jdbc = jdbc;
    }

    public record View(Long houseId, Long robotId, long version, boolean enabled,
                       String sourceMode, double samplingFps) {}
    public record WorkerStatus(String status, String source, Double inferenceMs,
                               long configVersion, Instant updatedAt) {}

    @Transactional(readOnly = true)
    public View get(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return view(houseId, null);
    }

    @Transactional
    public View update(Long accountId, Long houseId, boolean enabled) {
        access.lock(houseId);
        access.owner(accountId, houseId);
        int updated = jdbc.update("""
            UPDATE person_detection_configuration
            SET enabled=?, config_version=config_version+1, updated_at=CURRENT_TIMESTAMP
            WHERE house_id=? AND enabled<>?
            """, enabled, houseId, enabled);
        if (updated == 0) {
            var existing = jdbc.queryForList("SELECT config_version FROM person_detection_configuration WHERE house_id=?", houseId);
            if (existing.isEmpty()) {
                jdbc.update("""
                    INSERT INTO person_detection_configuration(house_id,enabled,source_mode,sampling_fps,config_version)
                    VALUES (?,?,'AUTO',1,1)
                    """, houseId, enabled);
            }
        }
        return view(houseId, null);
    }

    @Transactional(readOnly = true)
    public View gateway(Long robotId) {
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        return view(robot.getHouse().getHouseId(), robotId);
    }

    @Transactional(readOnly = true)
    public WorkerStatus status(Long accountId, Long houseId, Long robotId) {
        access.member(accountId, houseId);
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null
                && houseId.equals(r.getHouse().getHouseId()))
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        View desired = view(houseId, robot.getRobotId());
        if (!desired.enabled()) return new WorkerStatus("DISABLED", "NONE", null, desired.version(), null);
        var rows = jdbc.query("""
            SELECT config_version,worker_status,image_source,inference_ms,updated_at
            FROM person_worker_status WHERE robot_id=?
            """, (rs, row) -> new WorkerStatus(rs.getString(2), rs.getString(3),
                rs.getObject(4, Double.class), rs.getLong(1), rs.getTimestamp(5).toInstant()), robotId);
        if (rows.isEmpty()) return new WorkerStatus("ERROR", "NONE", null, desired.version(), null);
        WorkerStatus live = rows.get(0);
        if (live.configVersion() != desired.version() || live.updatedAt().isBefore(Instant.now().minusSeconds(15)))
            return new WorkerStatus("ERROR", "NONE", null, desired.version(), live.updatedAt());
        return live;
    }

    @Transactional
    public void report(Long robotId, long version, String status, String source, Double inferenceMs) {
        if (version < 0 || status == null || source == null
                || !java.util.Set.of("DISABLED", "STARTING", "RUNNING", "DEGRADED", "ERROR").contains(status)
                || !java.util.Set.of("NONE", "RGB", "IR").contains(source)
                || inferenceMs != null && (!Double.isFinite(inferenceMs) || inferenceMs < 0))
            throw error(400, "INVALID_PERSON_STATUS", "Trạng thái giám sát người không hợp lệ.");
        gateway(robotId); // Validate Robot and House assignment before accepting telemetry.
        jdbc.update("""
            INSERT INTO person_worker_status(robot_id,config_version,worker_status,image_source,inference_ms)
            VALUES (?,?,?,?,?)
            ON CONFLICT(robot_id) DO UPDATE SET config_version=EXCLUDED.config_version,
                worker_status=EXCLUDED.worker_status,image_source=EXCLUDED.image_source,
                inference_ms=EXCLUDED.inference_ms,updated_at=CURRENT_TIMESTAMP
            """, robotId, version, status, source, inferenceMs);
    }

    private View view(Long houseId, Long robotId) {
        var rows = jdbc.query("""
            SELECT config_version, enabled, source_mode, sampling_fps
            FROM person_detection_configuration WHERE house_id=?
            """, (rs, row) -> new View(houseId, robotId, rs.getLong(1), rs.getBoolean(2),
                    rs.getString(3), rs.getDouble(4)), houseId);
        return rows.isEmpty() ? new View(houseId, robotId, 0, false, "AUTO", 1.0) : rows.get(0);
    }
}
