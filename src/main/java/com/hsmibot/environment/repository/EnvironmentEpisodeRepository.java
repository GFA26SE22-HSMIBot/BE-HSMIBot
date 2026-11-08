package com.hsmibot.environment.repository;

import com.hsmibot.environment.entity.EnvironmentEpisode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface EnvironmentEpisodeRepository extends JpaRepository<EnvironmentEpisode, Long> {
    Optional<EnvironmentEpisode> findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
            Long houseId, Long robotId, String metric, String anomalyType);

    List<EnvironmentEpisode> findByHouseHouseIdAndRobotRobotIdOrderByMetric(Long houseId, Long robotId);
}
