package com.hsmibot.workflow.library;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.*;
import java.util.*;
public interface HouseWorkflowBindingRepository extends JpaRepository<HouseWorkflowBinding,Long> {
    Optional<HouseWorkflowBinding> findByHouseIdAndBindingId(Long houseId,Long bindingId);
    Page<HouseWorkflowBinding> findByHouseId(Long houseId,Pageable page);
    Page<HouseWorkflowBinding> findByHouseIdAndEnabledTrueAndMemberExecutionEnabledTrue(Long houseId,Pageable page);
}
