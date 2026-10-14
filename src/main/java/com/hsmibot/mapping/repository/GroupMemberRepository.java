package com.hsmibot.mapping.repository;
import com.hsmibot.mapping.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface GroupMemberRepository extends JpaRepository<EndpointGroupMember,EndpointGroupMemberId> {
List<EndpointGroupMember> findByEndpointGroupEndpointGroupIdOrderBySequenceNo(Long id); boolean existsByEndpointEndpointId(Long id);
}
