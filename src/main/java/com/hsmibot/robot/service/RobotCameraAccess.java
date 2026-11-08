package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single authorisation gate for every robot camera API. The robot id always comes from the path and is
 * resolved against the database, so a caller can never view a camera just by guessing an id, and the
 * House access policy (LIVE_VIEW: OWNER always, MEMBER by House policy, ADMIN never) is the only
 * permission model used. Both the MJPEG stream and the status endpoint call this, so the two can
 * never drift apart.
 */
@Service
public class RobotCameraAccess {
    private final RobotRepository robots;
    private final HousePolicyService policy;
    private final RobotCameraSettings settings;

    public RobotCameraAccess(RobotRepository robots, HousePolicyService policy, RobotCameraSettings settings) {
        this.robots = robots;
        this.policy = policy;
        this.settings = settings;
    }

    /**
     * Throws unless the account is an ACTIVE member of the robot's House with the LIVE_VIEW permission
     * and this Backend has a camera upstream configured for that robot. No upstream connection is made.
     */
    @Transactional(readOnly = true)
    public void requireViewable(Long accountId, Long robotId) {
        if (accountId == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        var robot = robots.findById(robotId).filter(candidate -> candidate.getHouse() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        policy.require(accountId, robot.getHouse().getHouseId(), HousePolicyService.Permission.LIVE_VIEW);
        if (!settings.isEnabled())
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CAMERA_DISABLED", "Camera trực tiếp đang tắt trên Backend.");
        if (!settings.serves(robotId))
            throw new ApiException(HttpStatus.NOT_FOUND, "CAMERA_NOT_CONFIGURED", "Robot chưa được cấu hình camera trực tiếp.");
    }
}
