package com.hsmibot.push.repository;
import com.hsmibot.push.entity.WebPushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface WebPushSubscriptionRepository extends JpaRepository<WebPushSubscription,Long> {
    Optional<WebPushSubscription> findByEndpoint(String endpoint);
    List<WebPushSubscription> findByAccountAccountIdAndEnabledTrue(Long accountId);
}
