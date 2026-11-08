package com.hsmibot.media;

import com.hsmibot.HsmibotApplication;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.MediaUploadFinalizer;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/** Separate Backend JVM used to persist real protocol states before the parent forcibly terminates it. */
public final class MediaCrashBoundaryWorker {
    private MediaCrashBoundaryWorker() {}

    public static void main(String[] args) throws Exception {
        String mode=value(args,"worker.mode");
        long robotId=number(args,"worker.robot-id");
        long mediaId=number(args,"worker.media-id");
        Path marker=Path.of(value(args,"worker.marker"));
        String[] springArgs=Arrays.stream(args).filter(arg->!arg.startsWith("--worker.")).toArray(String[]::new);

        System.out.println("CRASH_BOUNDARY_BACKEND_START "+mode);
        try(ConfigurableApplicationContext context=SpringApplication.run(HsmibotApplication.class,springArgs)) {
            System.out.println("CRASH_BOUNDARY_CONTEXT_READY");
            if(!"RECOVER".equals(mode)&&!"SERVE".equals(mode))prepareState(context,mode,robotId,mediaId);
            Files.writeString(marker,mode);
            System.out.println("CRASH_BOUNDARY_STATE_READY "+mode);
            new CountDownLatch(1).await();
        }
    }

    private static void prepareState(ConfigurableApplicationContext context,String mode,long robotId,long mediaId)
            throws Exception {
        var admission=context.getBean(MediaUploadAdmission.class);
        System.out.println("CRASH_BOUNDARY_ADMISSION_START "+mode);
        var storage=context.getBean(MediaStorage.class);
        var transitions=context.getBean(MediaStorageOperationTransitions.class);
        var attempt=admission.admit(robotId,mediaId);
        System.out.println("CRASH_BOUNDARY_ADMISSION_DONE "+mode);
        if("RECEIVING".equals(mode))return;

        byte[] bytes=new byte[3000];
        var staged=storage.stage(attempt.stagingToken().toString(),new ByteArrayInputStream(bytes),bytes.length);
        var transaction=new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        Boolean prepared=transaction.execute(tx->transitions.prepareUpload(mediaId,attempt.operationId(),
                attempt.generation(),attempt.attemptToken(),staged.size(),staged.sha256(),"image/jpeg",
                LocalDateTime.now(ZoneOffset.UTC)));
        if(!Boolean.TRUE.equals(prepared))throw new IllegalStateException("Could not persist PREPARED state");
        if("PREPARED".equals(mode))return;

        var published=storage.publish(attempt.objectKey(),"image/jpeg",staged);
        if(!new MediaStorage.StoredObject(attempt.objectKey(),"image/jpeg",bytes.length,staged.sha256()).equals(published))
            throw new IllegalStateException("Published object does not match staged bytes");
        if("PUBLISHED".equals(mode)||"BEFORE_FINALIZE".equals(mode))return;
        if("AFTER_FINALIZE".equals(mode)) {
            boolean finalized=context.getBean(MediaUploadFinalizer.class).finalizePublished(mediaId,attempt.operationId(),
                    attempt.generation(),attempt.attemptToken(),published,LocalDateTime.now(ZoneOffset.UTC));
            if(!finalized)throw new IllegalStateException("Could not finalize published object");
            return;
        }
        throw new IllegalArgumentException("Unknown crash boundary: "+mode);
    }

    private static String value(String[] args,String name) {
        String prefix="--"+name+"=";
        return Arrays.stream(args).filter(arg->arg.startsWith(prefix)).map(arg->arg.substring(prefix.length()))
                .findFirst().orElseThrow(()->new IllegalArgumentException("Missing "+name));
    }

    private static long number(String[] args,String name) {
        return Long.parseLong(value(args,name));
    }
}
