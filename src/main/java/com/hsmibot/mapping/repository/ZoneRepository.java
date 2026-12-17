package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface ZoneRepository extends JpaRepository<Zone,Long> {
@org.springframework.data.jpa.repository.EntityGraph(attributePaths = "map.house")
List<Zone> findByMapMapIdOrderByZoneId(Long map);
Optional<Zone> findByMapMapIdAndZoneId(Long map,Long id); boolean existsByMapMapIdAndZoneKey(Long map,String key);
Optional<Zone> findByMapMapIdAndZoneKey(Long map,String key);
}
