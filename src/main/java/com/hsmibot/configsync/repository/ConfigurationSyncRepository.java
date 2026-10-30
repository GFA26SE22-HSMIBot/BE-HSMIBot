package com.hsmibot.configsync.repository;

import com.hsmibot.configsync.entity.ConfigurationSyncRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface ConfigurationSyncRepository extends JpaRepository<ConfigurationSyncRequest,Long> {
    Optional<ConfigurationSyncRequest> findByRequestIdAndRobotRobotId(String requestId, Long robotId);
    Optional<ConfigurationSyncRequest> findFirstByRobotRobotIdOrderByIdDesc(Long robotId);
    List<ConfigurationSyncRequest> findByRobotRobotIdAndStatusInOrderById(Long robotId, Collection<String> statuses);
}
