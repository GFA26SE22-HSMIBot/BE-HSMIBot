package com.hsmibot.push.repository;
import com.hsmibot.push.entity.PushDelivery;
import org.springframework.data.jpa.repository.*;
import java.time.LocalDateTime; import java.util.*;
public interface PushDeliveryRepository extends JpaRepository<PushDelivery,Long> {
    Optional<PushDelivery> findByDedupeKey(String key);
    @Query("select p from PushDelivery p where p.status = 'PENDING' and p.nextAttemptAt <= :now order by p.deliveryId")
    List<PushDelivery> findPending(LocalDateTime now, org.springframework.data.domain.Pageable page);
}
