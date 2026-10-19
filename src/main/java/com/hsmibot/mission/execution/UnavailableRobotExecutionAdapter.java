package com.hsmibot.mission.execution;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import static com.hsmibot.house.service.HouseAccess.error;

@Configuration
public class UnavailableRobotExecutionAdapter {
    @Bean @ConditionalOnMissingBean(RobotExecutionPort.class)
    RobotExecutionPort robotExecutionPort() {
        return new RobotExecutionPort() {
            public boolean available(Long robotId) { return false; }
            public void dispatch(Command command) { throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình bộ thực thi Robot."); }
            public void cancel(Cancellation command) { throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình bộ thực thi Robot."); }
        };
    }
}
