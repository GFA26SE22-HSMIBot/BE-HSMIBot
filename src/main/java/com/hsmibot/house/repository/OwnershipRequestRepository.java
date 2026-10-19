package com.hsmibot.house.repository;
import com.hsmibot.house.entity.OwnershipRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface OwnershipRequestRepository extends JpaRepository<OwnershipRequest,UUID> {
    List<OwnershipRequest> findByHouseIdAndStatus(Long houseId,String status);
}
