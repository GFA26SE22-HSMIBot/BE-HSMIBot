package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface GroupRepository extends JpaRepository<EndpointGroup,Long> {
List<EndpointGroup> findByMapMapIdOrderByEndpointGroupId(Long map); Optional<EndpointGroup> findByMapMapIdAndEndpointGroupId(Long map,Long id);
}
