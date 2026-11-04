package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.api.MediaResponse;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.robot.entity.Robot;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Fenced upload path; not connected to HTTP until admission recovery and quota reconstruction are ready. */
@Service
public class DurableMediaUploadService {
    private final MediaRepository media;
    private final MediaStorage storage;
    private final MediaOperationLock mutex;
    private final MediaStorageOperationTransitions transitions;
    private final MediaUploadFinalizer finalizer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final long maxBytes;

    public DurableMediaUploadService(MediaRepository media,MediaStorage storage,MediaOperationLock mutex,
            MediaStorageOperationTransitions transitions,MediaUploadFinalizer finalizer,JdbcTemplate jdbc,
            PlatformTransactionManager manager,@Value("${app.media.max-size:26214400}") long maxBytes){
        this.media=media;this.storage=storage;this.mutex=mutex;this.transitions=transitions;this.finalizer=finalizer;
        this.jdbc=jdbc;this.transaction=new TransactionTemplate(manager);this.maxBytes=maxBytes;
    }

    public MediaResponse upload(long robotId,UploadAttemptContext attempt,MultipartFile file) throws IOException {
        Objects.requireNonNull(attempt);
        if(robotId<=0 || file==null || file.isEmpty() || file.getSize()>maxBytes)
            throw error(HttpStatus.BAD_REQUEST,"MEDIA_FILE_INVALID");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Upload must acquire mutex before transaction");
        String type=file.getContentType()==null?"":file.getContentType().toLowerCase(Locale.ROOT);
        try{
            return mutex.withLock(attempt.mediaId(),()->{
                transaction.executeWithoutResult(tx->{validateReceiving(robotId,attempt,type);});
                final MediaStorage.StagedObject staged;
                try(var input=file.getInputStream()){staged=storage.stage(attempt.stagingToken().toString(),input,file.getSize());}
                catch(IOException e){throw new java.io.UncheckedIOException(e);}
                boolean prepared=Boolean.TRUE.equals(transaction.execute(tx->{
                    validateReceiving(robotId,attempt,type);
                    return transitions.prepareUpload(attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),staged.size(),staged.sha256(),type,now());
                }));
                if(!prepared)throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
                final boolean finalized;
                try{finalized=finalizer.publishAndFinalize(attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),
                        attempt.objectKey(),type,staged,now(),()->validateOwner(robotId,attempt.mediaId(),type));}
                catch(IOException e){throw new java.io.UncheckedIOException(e);}
                if(!finalized)throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
                return Objects.requireNonNull(transaction.execute(tx->{
                    Media row=validateOwner(robotId,attempt.mediaId(),type);
                    var verified=jdbc.queryForList("""
                        select operation_id from media_storage_operation where media_id=? and operation_id=? and generation=?
                          and attempt_token=? and staging_token=? and object_key=? and status='FINALIZED' and accounting_status='APPLIED' for update
                        """,java.util.UUID.class,attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),attempt.stagingToken(),attempt.objectKey());
                    if(verified.size()!=1 || !"AVAILABLE".equals(row.getUploadStatus()))throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
                    return MediaResponse.from(row);
                }));
            });
        }catch(java.io.UncheckedIOException e){throw e.getCause();}
    }

    private void validateReceiving(long robotId,UploadAttemptContext attempt,String type){
        validateOwner(robotId,attempt.mediaId(),type);
        var matched=jdbc.queryForList("""
            select o.operation_id from media_storage_operation o join media_quota_reservation r on r.operation_id=o.operation_id
            where o.media_id=? and o.operation_id=? and o.generation=? and o.attempt_token=? and o.staging_token=?
              and o.object_key=? and o.operation_type='UPLOAD' and o.status='RECEIVING' and o.accounting_status='PENDING'
              and r.status='HELD' and r.staging_bytes>=? for update of o, r
            """,java.util.UUID.class,attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),attempt.stagingToken(),attempt.objectKey(),maxBytes);
        if(matched.size()!=1)throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
    }

    private Media validateOwner(long robotId,long mediaId,String type){
        Media row=media.lockById(mediaId).orElseThrow(()->error(HttpStatus.NOT_FOUND,"MEDIA_NOT_FOUND"));
        Robot robot=row.getMissionEvent()==null?null:row.getMissionEvent().getRobot();
        if(robot==null && row.getMissionEvent()!=null && row.getMissionEvent().getMission()!=null)robot=row.getMissionEvent().getMission().getRobot();
        if(robot==null && row.getAlert()!=null && row.getAlert().getMissionEvent()!=null){
            var event=row.getAlert().getMissionEvent();robot=event.getRobot()!=null?event.getRobot():event.getMission()==null?null:event.getMission().getRobot();
        }
        if(robot==null || !Objects.equals(robot.getRobotId(),robotId))throw error(HttpStatus.FORBIDDEN,"MEDIA_ROBOT_MISMATCH");
        if("DELETED".equals(row.getUploadStatus()))throw error(HttpStatus.CONFLICT,"MEDIA_DELETED");
        var accepted="VIDEO".equalsIgnoreCase(row.getMediaType())?Set.of("video/mp4","video/webm","video/quicktime"):Set.of("image/jpeg","image/png","image/webp");
        if(!accepted.contains(type))throw error(HttpStatus.BAD_REQUEST,"MEDIA_TYPE_MISMATCH");
        return row;
    }
    private static LocalDateTime now(){return LocalDateTime.now(ZoneOffset.UTC);}
    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"Không thể hoàn tất upload media.");}
}
