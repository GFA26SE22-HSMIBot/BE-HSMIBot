package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.api.MediaResponse;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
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
import java.util.HexFormat;
import java.nio.file.FileAlreadyExistsException;

/** Fenced upload path invoked by the gateway after admission and startup recovery. */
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
    private final com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents;
    private final com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents;

    @org.springframework.beans.factory.annotation.Autowired
    public DurableMediaUploadService(MediaRepository media,MediaStorage storage,MediaOperationLock mutex,
            MediaStorageOperationTransitions transitions,MediaUploadFinalizer finalizer,JdbcTemplate jdbc,
            PlatformTransactionManager manager,@Value("${app.media.max-size:26214400}") long maxBytes,
            com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
            com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents){
        this.media=media;this.storage=storage;this.mutex=mutex;this.transitions=transitions;this.finalizer=finalizer;
        this.jdbc=jdbc;this.transaction=new TransactionTemplate(manager);this.maxBytes=maxBytes;
        this.liveEvents=liveEvents;this.liveFireEvents=liveFireEvents;
    }

    public DurableMediaUploadService(MediaRepository media,MediaStorage storage,MediaOperationLock mutex,
            MediaStorageOperationTransitions transitions,MediaUploadFinalizer finalizer,JdbcTemplate jdbc,
            PlatformTransactionManager manager,long maxBytes){
        this(media,storage,mutex,transitions,finalizer,jdbc,manager,maxBytes,null,null);
    }

    public MediaResponse upload(long robotId,UploadAttemptContext attempt,MultipartFile file) {
        Objects.requireNonNull(attempt);
        if(robotId<=0 || file==null || file.isEmpty() || file.getSize()>maxBytes)
            throw error(HttpStatus.BAD_REQUEST,"MEDIA_FILE_INVALID");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Upload must acquire mutex before transaction");
        String type=file.getContentType()==null?"":file.getContentType().toLowerCase(Locale.ROOT);
        try{
            return mutex.withLock(attempt.mediaId(),()->{
                var prior=transaction.execute(tx->findAttempt(robotId,attempt,type));
                if(prior==null)throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
                if(!"RECEIVING".equals(prior.status())){
                    try{return retry(robotId,attempt,file,type,prior);}
                    catch(IOException e){throw new java.io.UncheckedIOException(e);}
                }
                MediaStorage.StagedObject staged;
                try(var input=file.getInputStream()){
                    try {
                        staged=storage.stage(attempt.stagingToken().toString(),input,file.getSize());
                    } catch(FileAlreadyExistsException existingStage) {
                        var existing=storage.inspectStaging(attempt.stagingToken().toString());
                        String incomingSha=sha256(file);
                        if(existing.size()!=file.getSize() || !existing.sha256().equals(incomingSha))
                            throw error(HttpStatus.CONFLICT,"MEDIA_STAGING_MISMATCH");
                        staged=existing;
                    }
                } catch(IOException e){throw new java.io.UncheckedIOException(e);}
                final MediaStorage.StagedObject preparedStage=staged;
                boolean prepared=Boolean.TRUE.equals(transaction.execute(tx->{
                    Media current=validateOwner(robotId,attempt.mediaId(),type);
                    if(current.getCaptureRequest()!=null) {
                        var capture=current.getCaptureRequest();
                        if(!Objects.equals(capture.getLocalSizeBytes(),preparedStage.size())
                                || !Objects.equals(capture.getLocalSha256(),preparedStage.sha256())
                                || !Objects.equals(capture.getLocalMimeType(),type))
                            throw error(HttpStatus.CONFLICT,"CAPTURE_CONTENT_MISMATCH");
                    }
                    validateReceiving(robotId,attempt,type);
                    return transitions.prepareUpload(attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),preparedStage.size(),preparedStage.sha256(),type,now());
                }));
                if(!prepared)throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
                return completePrepared(robotId,attempt,type,preparedStage);
            });
        }catch(java.io.UncheckedIOException e){
            throw error(HttpStatus.BAD_GATEWAY,"MEDIA_STORAGE_UPLOAD_FAILED");
        }
    }

    private MediaResponse completePrepared(long robotId,UploadAttemptContext attempt,String type,
                                           MediaStorage.StagedObject staged) {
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
    }

    private record AttemptState(String status,long size,String sha256) {}

    /** Called under the Media mutex in a short transaction; no filesystem access. */
    private AttemptState findAttempt(long robotId,UploadAttemptContext attempt,String type){
        Media row=validateOwner(robotId,attempt.mediaId(),type);
        var rows=jdbc.queryForList("""
            select status,accounting_status,expected_size,expected_sha256,content_type
            from media_storage_operation where media_id=? and operation_id=? and generation=? and attempt_token=?
              and staging_token=? and object_key=? and operation_type='UPLOAD' for update
            """,attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),attempt.stagingToken(),attempt.objectKey());
        if(rows.size()!=1)return null;
        var op=rows.get(0); String status=(String)op.get("status");
        if("RECEIVING".equals(status)){validateReceiving(robotId,attempt,type);return new AttemptState(status,0,null);}
        if(!Set.of("PREPARED","FINALIZED").contains(status) || !type.equals(op.get("content_type")) ||
                !(op.get("expected_size") instanceof Number size) || !(op.get("expected_sha256") instanceof String sha))return null;
        if("PREPARED".equals(status) && !"PENDING".equals(op.get("accounting_status")))return null;
        if("FINALIZED".equals(status) && (!"APPLIED".equals(op.get("accounting_status")) || !"AVAILABLE".equals(row.getUploadStatus())
                || !"LOCAL_VPS".equals(row.getStorageProvider()) || !attempt.objectKey().equals(row.getObjectKey())
                || !Objects.equals(size.longValue(),row.getStorageSizeBytes()) || !sha.equals(row.getStorageSha256())
                || !type.equals(row.getMimeType())))return null;
        return new AttemptState(status,size.longValue(),sha);
    }

    private MediaResponse retry(long robotId,UploadAttemptContext attempt,MultipartFile file,String type,AttemptState prior) throws IOException {
        var digest=sha256(file);
        if(file.getSize()!=prior.size() || !digest.equals(prior.sha256()))throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_CONTENT_MISMATCH");
        if("PREPARED".equals(prior.status())){
            var staged=storage.inspectStaging(attempt.stagingToken().toString());
            if(!attempt.stagingToken().toString().equals(staged.token()) || staged.size()!=prior.size() || !prior.sha256().equals(staged.sha256()))throw error(HttpStatus.CONFLICT,"MEDIA_STAGING_MISMATCH");
            if(!finalizer.publishAndFinalize(attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),
                    attempt.objectKey(),type,staged,now(),()->validateOwner(robotId,attempt.mediaId(),type)))
                throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
        } else {
            var canonical=storage.inspect(attempt.objectKey(),type);
            if(canonical.size()!=prior.size() || !prior.sha256().equals(canonical.sha256()))throw error(HttpStatus.CONFLICT,"MEDIA_CANONICAL_MISMATCH");
        }
        return Objects.requireNonNull(transaction.execute(tx->{
            var current=findAttempt(robotId,attempt,type);
            if(current==null || !"FINALIZED".equals(current.status()) || current.size()!=prior.size() || !prior.sha256().equals(current.sha256()))
                throw error(HttpStatus.CONFLICT,"MEDIA_ATTEMPT_STALE");
            return MediaResponse.from(validateOwner(robotId,attempt.mediaId(),type));
        }));
    }

    private String sha256(MultipartFile file) throws IOException {
        final java.security.MessageDigest digest;
        try{digest=java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        long count=0;
        try(var input=file.getInputStream()){
            byte[] buffer=new byte[65536]; int n;
            while((n=input.read(buffer))!=-1){count+=n;if(count>maxBytes || count>file.getSize())throw new IOException("Upload exceeds declared size");digest.update(buffer,0,n);}
        }
        if(count!=file.getSize())throw new IOException("Upload size does not match declaration");
        return HexFormat.of().formatHex(digest.digest());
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
        MediaOwnershipValidator.requireRobotHouse(row,robotId,liveEvents,liveFireEvents,jdbc);
        if(row.getCaptureRequest()!=null && !Objects.equals(row.getCaptureRequest().getLocalMimeType(),type))
            throw error(HttpStatus.BAD_REQUEST,"MEDIA_TYPE_MISMATCH");
        if("DELETED".equals(row.getUploadStatus()))throw error(HttpStatus.CONFLICT,"MEDIA_DELETED");
        var accepted="VIDEO".equalsIgnoreCase(row.getMediaType())?Set.of("video/mp4","video/webm","video/quicktime"):Set.of("image/jpeg","image/png","image/webp");
        if(!accepted.contains(type))throw error(HttpStatus.BAD_REQUEST,"MEDIA_TYPE_MISMATCH");
        return row;
    }
    private static LocalDateTime now(){return LocalDateTime.now(ZoneOffset.UTC);}
    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"Không thể hoàn tất upload media.");}
}
