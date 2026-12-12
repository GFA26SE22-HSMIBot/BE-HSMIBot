package com.hsmibot.house.repository;

import com.hsmibot.house.entity.HouseMemberPermission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HouseMemberPermissionRepository extends JpaRepository<HouseMemberPermission, Long> {
    List<HouseMemberPermission> findByHouseId(Long houseId);

    Optional<HouseMemberPermission> findByHouseIdAndHouseMemberId(Long houseId, Long houseMemberId);
}
