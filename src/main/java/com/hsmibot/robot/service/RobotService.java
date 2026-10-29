package com.hsmibot.robot.service;

import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;
import static com.hsmibot.house.service.HouseAccess.error;

/** Registers the physical robot record a House uses; MQTT still targets exactly the configured robot ID. */
@Service
public class RobotService {
    @Schema(name="RobotCreateRequest")
    public record Create(
            @NotBlank @Size(max=255) @Schema(description="Tên hiển thị", example="HSMIBot phòng khách", requiredMode=Schema.RequiredMode.REQUIRED) String robotName,
            @NotBlank @Size(max=255) @Schema(description="Số serial duy nhất trên toàn hệ thống", example="HSMI-PI5-0001", requiredMode=Schema.RequiredMode.REQUIRED) String serialNumber,
            @Size(max=255) @Schema(description="Model tùy chọn", example="HSMIBot-MK1") String model) {}
    @Schema(name="RobotView")
    public record View(
            @Schema(example="5") Long robotId, @Schema(example="1") Long houseId,
            @Schema(example="HSMIBot phòng khách") String robotName, @Schema(example="HSMI-PI5-0001") String serialNumber,
            @Schema(example="HSMIBot-MK1", nullable=true) String model,
            @Schema(description="ONLINE/OFFLINE do telemetry cập nhật", example="OFFLINE") String status,
            @Schema(description="Map READY của House tại thời điểm tạo", example="3", nullable=true) Long currentMapId,
            @Schema(nullable=true) LocalDateTime lastSeenAt) {}

    private final RobotRepository robots;
    private final MapRepository maps;
    private final HouseAccess access;
    public RobotService(RobotRepository robots, MapRepository maps, HouseAccess access) {
        this.robots = robots; this.maps = maps; this.access = access;
    }

    @Transactional
    public View create(Long accountId, Long houseId, Create body) {
        var house = access.lock(houseId);
        access.owner(accountId, houseId);
        String serial = body.serialNumber().trim();
        if (robots.existsBySerialNumberIgnoreCase(serial))
            throw error(409, "ROBOT_SERIAL_EXISTS", "Số serial robot đã được đăng ký.");
        var r = new Robot();
        r.setHouse(house); r.setRobotName(body.robotName().trim()); r.setSerialNumber(serial);
        r.setModel(body.model() == null || body.model().isBlank() ? null : body.model().trim());
        r.setStatus("OFFLINE");
        maps.findByHouseHouseId(houseId).filter(m -> "READY".equals(m.getStatus())).ifPresent(r::setCurrentMap);
        return view(robots.saveAndFlush(r));
    }

    @Transactional(readOnly=true)
    public List<View> list(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return robots.findByHouseHouseIdOrderByRobotId(houseId).stream().map(this::view).toList();
    }

    private View view(Robot r) {
        return new View(r.getRobotId(), r.getHouse().getHouseId(), r.getRobotName(), r.getSerialNumber(), r.getModel(),
                r.getStatus(), r.getCurrentMap() == null ? null : r.getCurrentMap().getMapId(), r.getLastSeenAt());
    }
}
