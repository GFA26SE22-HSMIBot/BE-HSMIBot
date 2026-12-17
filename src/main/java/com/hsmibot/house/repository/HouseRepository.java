package com.hsmibot.house.repository;
import com.hsmibot.house.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface HouseRepository extends JpaRepository<House,Long> {
boolean existsByOwnerAccountAccountId(Long accountId);
@Lock(LockModeType.PESSIMISTIC_READ)
@Query("select h from House h where h.houseId = :id")
Optional<House> lockForRead(@Param("id") Long id);
@Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select h from House h where h.houseId=:id") Optional<House> lock(@Param("id") Long id);
@Query("select h from House h join HouseMember m on m.house=h where m.account.accountId=:id and m.status=com.hsmibot.house.entity.MemberStatus.ACTIVE order by h.houseId desc")
Page<House> mine(@Param("id") Long id, Pageable page);
}
