package com.hsmibot.house.repository;
import com.hsmibot.house.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface HouseMemberRepository extends JpaRepository<HouseMember,Long> {
boolean existsByAccountAccountId(Long accountId);
boolean existsByAccountAccountIdAndStatusAndRole(Long accountId, MemberStatus status, MemberRole role);
List<HouseMember> findByHouseHouseIdAndStatusAndAccountIsNotNull(Long house, MemberStatus status);
@EntityGraph(attributePaths = {"house", "house.ownerAccount"})
Optional<HouseMember> findByHouseHouseIdAndAccountAccountId(Long house, Long account);
Optional<HouseMember> findByHouseHouseIdAndAccountEmail(Long house, String email);
Optional<HouseMember> findByHouseHouseIdAndHouseMemberId(Long house, Long member);
Page<HouseMember> findByHouseHouseId(Long house, Pageable page);
Page<HouseMember> findByHouseHouseIdAndStatus(Long house, MemberStatus status, Pageable page);
}
