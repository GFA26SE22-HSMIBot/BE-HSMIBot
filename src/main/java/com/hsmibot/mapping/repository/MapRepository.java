package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface MapRepository extends JpaRepository<RobotMap,Long> {
Optional<RobotMap> findByHouseHouseId(Long hid); boolean existsByBundleKey(String key);
}
