package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface EndpointRepository extends JpaRepository<Endpoint,Long> {
List<Endpoint> findByMapMapIdOrderByEndpointId(Long map); Optional<Endpoint> findByMapMapIdAndEndpointId(Long map,Long id); boolean existsByMapMapIdAndEndpointKey(Long map,String key);
Optional<Endpoint> findByMapMapIdAndEndpointKey(Long map,String key);
List<Endpoint> findByMapMapIdAndZoneIdOrderByZoneSequenceNo(Long map,Long zone);
}
