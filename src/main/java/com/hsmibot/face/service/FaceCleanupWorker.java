package com.hsmibot.face.service;
import com.hsmibot.face.repository.*;
import com.hsmibot.face.entity.ImageStatus;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.io.IOException;

@Component @EnableScheduling
@ConditionalOnProperty(name="app.face.cleanup-enabled",havingValue="true",matchIfMissing=true)
public class FaceCleanupWorker {
 private final PrivateFaceStorage storage;private final FaceImageRepository images;
 private final FileCleanupJobRepository jobs;private final TransactionTemplate tx;private final Clock clock;
 public FaceCleanupWorker(PrivateFaceStorage storage,FaceImageRepository images,FileCleanupJobRepository jobs,
   PlatformTransactionManager manager,Clock clock) {
   this.storage=storage;this.images=images;this.jobs=jobs;this.tx=new TransactionTemplate(manager);this.clock=clock;
 }
 @Scheduled(fixedDelayString="${app.face.cleanup-delay:60000}",initialDelayString="${app.face.cleanup-delay:60000}")
 public void run() {
   for(var candidate:jobs.findTop20ByNextAttemptAtLessThanEqualOrderByJobId(clock.instant())) {
     tx.executeWithoutResult(s->{
       var j=jobs.lock(candidate.getJobId()).orElse(null);if(j==null||j.getNextAttemptAt().isAfter(clock.instant()))return;
       try {
         if(j.getImageId()!=null) {
           var image=images.findById(j.getImageId()).orElse(null);
           if(image!=null&&image.getStatus()!=ImageStatus.DELETING) {jobs.delete(j);return;}
         }
         storage.delete(j.getStorageKey());
         if(j.getImageId()!=null) images.findById(j.getImageId()).ifPresent(images::delete);
         jobs.delete(j);
       } catch(IOException failure) {
         j.setAttempts(j.getAttempts()+1);j.setNextAttemptAt(clock.instant().plusSeconds(Math.min(3600L,60L*j.getAttempts())));
         jobs.save(j);
       }
     });
   }
   // One-day grace excludes in-flight uploads. Only generated keys/staging files in dedicated root.
   try {
     for(var key:storage.oldFiles(clock.instant().minus(Duration.ofDays(1)))) {
       if(key.startsWith("stage-"))storage.deleteStaging(key);
       else if(!images.existsByStorageKey(key)&&jobs.findByStorageKey(key).isEmpty())storage.delete(key);
     }
   } catch(IOException ignored) {
     // Next scheduled pass retries; never log keys or face data.
   }
 }
}
