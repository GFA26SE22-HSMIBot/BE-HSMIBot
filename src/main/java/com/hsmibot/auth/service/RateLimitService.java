package com.hsmibot.auth.service;

import com.hsmibot.auth.entity.AuthRateLimit;
import com.hsmibot.auth.repository.AuthRateLimitRepository;
import com.hsmibot.common.api.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.HexFormat;

@Service
public class RateLimitService {
    private final AuthRateLimitRepository repository;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public RateLimitService(AuthRateLimitRepository repository, PlatformTransactionManager manager, Clock clock) {
        this.repository = repository; this.clock = clock;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Independent transactions retain counters even when the enclosing auth request fails.
    public void consume(String scope, String value, int max, Duration window, String errorCode) {
        String key = hash(scope + "\0" + value);
        try {
            transaction.executeWithoutResult(status -> {
                if (!repository.existsById(key)) {
                    var bucket = new AuthRateLimit();
                    bucket.setBucketKey(key); bucket.setWindowStartedAt(clock.instant());
                    repository.saveAndFlush(bucket);
                }
            });
        } catch (DataIntegrityViolationException race) {
            // Concurrent first insertion won. Its transaction committed; lock that row below.
        }
        boolean allowed = Boolean.TRUE.equals(transaction.execute(status -> {
            var bucket = repository.lock(key).orElseThrow();
            var now = clock.instant();
            if (!bucket.getWindowStartedAt().plus(window).isAfter(now)) {
                bucket.setWindowStartedAt(now); bucket.setAttempts(0);
            }
            if (bucket.getAttempts() >= max) return false;
            bucket.setAttempts(bucket.getAttempts() + 1);
            repository.save(bucket);
            return true;
        }));
        if (!allowed) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, errorCode,
            "Bạn đã thử quá nhiều lần. Vui lòng thử lại sau.");
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
