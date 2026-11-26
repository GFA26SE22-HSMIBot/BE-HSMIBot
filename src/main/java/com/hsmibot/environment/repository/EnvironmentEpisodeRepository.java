package com.hsmibot.environment.repository;

import com.hsmibot.environment.entity.EnvironmentEpisode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface EnvironmentEpisodeRepository extends JpaRepository<EnvironmentEpisode, Long> {
    Optional<EnvironmentEpisode> findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
            Long houseId, Long robotId, String metric, String anomalyType);

    List<EnvironmentEpisode> findByHouseHouseIdAndRobotRobotIdOrderByMetric(Long houseId, Long robotId);

    @Modifying
    @Query("update EnvironmentEpisode e set e.state = 'NORMAL', e.firstBreachAt = null, e.lastObservedAt = null where e.house.houseId = :houseId and e.metric = :metric and e.anomalyType <> 'ENVIRONMENT_SENSOR_OFFLINE' and e.state = 'PENDING'")
    int resetPendingForThresholdChange(@Param("houseId") Long houseId, @Param("metric") String metric);
}
