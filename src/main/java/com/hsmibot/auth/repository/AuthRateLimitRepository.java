package com.hsmibot.auth.repository;

import com.hsmibot.auth.entity.AuthRateLimit;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.util.Optional;

public interface AuthRateLimitRepository extends JpaRepository<AuthRateLimit, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AuthRateLimit r where r.bucketKey = :key")
    Optional<AuthRateLimit> lock(String key);
}
