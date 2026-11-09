package com.hsmibot.media.service;

import com.hsmibot.media.entity.CaptureRequest;
import com.hsmibot.media.repository.CaptureRequestRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;

/** Queued jobs only. Never takes Media/ledger locks, releases quota or touches storage. */
@Component
public class CaptureQueueExpiry {
    private final CaptureRequestRepository requests;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final boolean enabled;

    public CaptureQueueExpiry(CaptureRequestRepository requests,Clock clock,PlatformTransactionManager manager,
            @Value("${app.media.capture.expiry.enabled:true}") boolean enabled) {
        this.requests=requests;this.clock=clock;this.enabled=enabled;
        transaction=new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(initialDelayString="${app.media.capture.expiry.poll-ms:60000}",
               fixedDelayString="${app.media.capture.expiry.poll-ms:60000}")
    public void tick(){if(enabled)runOnce();}

    public int runOnce() {
        var cutoff=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);
        int changed=0;
        for(var id:requests.expiredQueued(cutoff,PageRequest.of(0,100))) {
            // One capture row per transaction: no cross-job lock cycle and no
            // upward House/Robot lock after acquiring the capture lock.
            if(Boolean.TRUE.equals(transaction.execute(tx->requests.lock(id)
                    .map(r->expire(r,cutoff)).orElse(false))))changed++;
        }
        return changed;
    }

    static boolean isExpired(CaptureRequest r,LocalDateTime now) {
        return "QUEUED".equals(r.getStatus()) && r.getQueueExpiresAt()!=null && !r.getQueueExpiresAt().isAfter(now);
    }

    static boolean expire(CaptureRequest r,LocalDateTime now) {
        if(!isExpired(r,now))return false;
        r.setStatus("CANCELED");r.setCancellationReason("QUEUE_EXPIRED");r.setUpdatedAt(now);
        return true;
    }
}
