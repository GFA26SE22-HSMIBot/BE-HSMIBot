package com.hsmibot.house.repository;
import com.hsmibot.house.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface SensorThresholdRepository extends JpaRepository<SensorThreshold,Long> {
List<SensorThreshold> findByHouseHouseIdOrderByMetric(Long house);
Optional<SensorThreshold> findByHouseHouseIdAndMetric(Long house, String metric);
}
