package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface MapRepository extends JpaRepository<RobotMap,Long> {
List<RobotMap> findByHouseHouseIdOrderByMapId(Long hid);
Optional<RobotMap> findByMapIdAndHouseHouseId(Long mapId,Long hid);
Optional<RobotMap> findByHouseHouseIdAndRobotMapKey(Long hid,String robotMapKey);
boolean existsByHouseHouseIdAndRobotMapKey(Long hid,String robotMapKey);
boolean existsByBundleKey(String key);
}
