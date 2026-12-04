package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Transaction-only admission foundation. Not wired to the legacy multipart upload path. */
@Service
public class MediaUploadAdmission {
    public static final class Attempt {
        private final long mediaId;
        private final UUID operationId;
        private final long generation;
        private final UUID attemptToken;
        private final UUID stagingToken;
        private final String objectKey;

        public Attempt(long mediaId,UUID operationId,long generation,UUID attemptToken,UUID stagingToken,String objectKey) {
            this.mediaId=mediaId;this.operationId=operationId;this.generation=generation;
            this.attemptToken=attemptToken;this.stagingToken=stagingToken;this.objectKey=objectKey;
        }
        public long mediaId(){return mediaId;}
        public UUID operationId(){return operationId;}
        public long generation(){return generation;}
        public UUID attemptToken(){return attemptToken;}
        public UUID stagingToken(){return stagingToken;}
        public String objectKey(){return objectKey;}
    }
    private final MediaRepository media;
    private final MediaOperationLock mutex;
    private final MediaStorageOperationTransitions transitions;
    private final JdbcTemplate jdbc;
    private final MediaStorage storage;
    private final TransactionTemplate transaction;
    private final long maxFileBytes, spoolBytes, quotaBytes;
    private final String account;
    private final com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents;
    private final com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents;

    public MediaUploadAdmission(MediaRepository media, MediaOperationLock mutex, MediaStorageOperationTransitions transitions,
            JdbcTemplate jdbc, MediaStorage storage, PlatformTransactionManager manager,
            @Value("${app.media.max-size:26214400}") long maxFileBytes,
            @Value("${app.media.admission-spool-reserve-bytes:28311552}") long spoolBytes,
            @Value("${app.media.max-total-bytes:5368709120}") long quotaBytes,
            @Value("${app.media.quota-account:vps}") String account) {
        this(media,mutex,transitions,jdbc,storage,manager,maxFileBytes,spoolBytes,quotaBytes,account,null,null);
    }

    @Autowired
    public MediaUploadAdmission(MediaRepository media, MediaOperationLock mutex, MediaStorageOperationTransitions transitions,
            JdbcTemplate jdbc, MediaStorage storage, PlatformTransactionManager manager,
            @Value("${app.media.max-size:26214400}") long maxFileBytes,
            @Value("${app.media.admission-spool-reserve-bytes:28311552}") long spoolBytes,
            @Value("${app.media.max-total-bytes:5368709120}") long quotaBytes,
            @Value("${app.media.quota-account:vps}") String account,
            com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
            com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents) {
        if(maxFileBytes<=0 || spoolBytes<maxFileBytes || quotaBytes<=0 ||
                account==null || account.isBlank() || account.length()>64)
            throw new IllegalArgumentException("Invalid upload admission configuration");
        Math.addExact(maxFileBytes, spoolBytes);
        this.media=media;this.mutex=mutex;this.transitions=transitions;this.jdbc=jdbc;this.storage=storage;
        this.transaction=new TransactionTemplate(manager);
        this.maxFileBytes=maxFileBytes;this.spoolBytes=spoolBytes;this.quotaBytes=quotaBytes;this.account=account;
        this.liveEvents=liveEvents;
        this.liveFireEvents=liveFireEvents;
    }

    public MediaUploadAdmission(MediaRepository media,MediaOperationLock mutex,MediaStorageOperationTransitions transitions,
            JdbcTemplate jdbc,PlatformTransactionManager manager,long maxFileBytes,long spoolBytes,String account) {
        this(media,mutex,transitions,jdbc,null,manager,maxFileBytes,spoolBytes,5368709120L,account,null,null);
    }

    /** The gateway key must already have been authenticated by the caller. */
    public Attempt admit(long robotId,long mediaId) {
        if(robotId<=0 || mediaId<=0)throw error(HttpStatus.BAD_REQUEST,"INVALID_REQUEST");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Admission must acquire mutex before starting transaction");
        return mutex.withLock(mediaId,()->{
            for(int attempt=0;;attempt++){
                try{return Objects.requireNonNull(transaction.execute(status->admitLocked(robotId,mediaId)));}
                catch(RuntimeException failure){
                    // PostgreSQL aborts the transaction on a detected deadlock. Only retry once,
                    // after TransactionTemplate has completed rollback; never retry unknown outcomes.
                    if(attempt!=0 || !hasSqlState(failure,"40P01"))throw failure;
                }
            }
        });
    }

    public void initializeQuotaAccount() {
        LocalDateTime now=LocalDateTime.now(ZoneOffset.UTC);
        transaction.executeWithoutResult(status-> {
            Boolean h2=jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection ->
                    "H2".equals(connection.getMetaData().getDatabaseProductName()));
            if (Boolean.TRUE.equals(h2)) {
                jdbc.update("""
                    insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at)
                    select ?,?,0,0,? where not exists (select 1 from media_quota_account where account_id=?)
                    """,account,quotaBytes,now,account);
            } else {
                jdbc.update("""
                    insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at)
                    values (?,?,0,0,?) on conflict(account_id) do nothing
                    """,account,quotaBytes,now);
            }
        });
    }

    private static boolean hasSqlState(Throwable failure,String expected){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())
            if(cause instanceof java.sql.SQLException sql && expected.equals(sql.getSQLState()))return true;
        return false;
    }

    private Attempt admitLocked(long robotId,long mediaId) {
        Media row=media.lockById(mediaId).orElseThrow(()->error(HttpStatus.NOT_FOUND,"MEDIA_NOT_FOUND"));
        long house=MediaOwnershipValidator.requireRobotHouse(row,robotId,liveEvents,liveFireEvents,jdbc);
        String state=Objects.requireNonNullElse(row.getUploadStatus(),"PENDING");
        if ("DELETED".equals(state)) throw error(HttpStatus.CONFLICT,"MEDIA_DELETED");
        if ("AVAILABLE".equals(state)) {
            var completed=jdbc.queryForList("""
                select o.operation_id,o.generation,o.attempt_token,o.staging_token,o.object_key
                from media_storage_operation o
                join media_quota_reservation r on r.operation_id=o.operation_id
                where o.media_id=? and o.operation_type='UPLOAD' and o.status='FINALIZED'
                  and o.accounting_status='APPLIED' and r.status in ('HELD','RELEASED')
                order by o.generation desc limit 1
                """,mediaId);
            if(completed.size()==1) {
                var op=completed.get(0);
                return new Attempt(mediaId,(UUID)op.get("operation_id"),((Number)op.get("generation")).longValue(),
                        (UUID)op.get("attempt_token"),(UUID)op.get("staging_token"),(String)op.get("object_key"));
            }
            throw error(HttpStatus.CONFLICT,"MEDIA_LEGACY_UPLOAD_UNVERIFIED");
        }
        if(!Set.of("PENDING","UPLOADING","FAILED").contains(state))throw error(HttpStatus.CONFLICT,"MEDIA_NOT_ADMISSIBLE");
        var legacy=jdbc.queryForList("select status from media_upload_intent where media_id=? for update",String.class,mediaId);
        if(legacy.stream().anyMatch(s->!"FINALIZED".equals(s)))throw error(HttpStatus.CONFLICT,"MEDIA_OPERATION_PENDING");
        var active=jdbc.queryForList("""
            select o.operation_id,o.generation,o.attempt_token,o.staging_token,o.object_key,
                   r.spool_bytes,r.status reservation_status
            from media_storage_operation o
            join media_quota_reservation r on r.operation_id=o.operation_id
            where o.media_id=? and o.operation_type='UPLOAD' and o.status in ('RECEIVING','PREPARED')
            """,mediaId);
        if(active.size()==1) {
            var op=active.get(0);
            if(!"HELD".equals(op.get("reservation_status")) ||
                    ((Number)op.get("spool_bytes")).longValue()!=0 ||
                    !transitions.reserveUploadRetrySpool(mediaId,(UUID)op.get("operation_id"),
                            ((Number)op.get("generation")).longValue(),(UUID)op.get("attempt_token"),spoolBytes,now()))
                throw error(HttpStatus.CONFLICT,"MEDIA_OPERATION_PENDING");
            return new Attempt(mediaId,(UUID)op.get("operation_id"),((Number)op.get("generation")).longValue(),
                    (UUID)op.get("attempt_token"),(UUID)op.get("staging_token"),(String)op.get("object_key"));
        }
        Integer unresolved=jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status in ('RECEIVING','PREPARED','DELETE_PREPARED','DELETE_EFFECT_CONFIRMED','CONFLICT')",Integer.class,mediaId);
        if(unresolved==null || unresolved!=0)throw error(HttpStatus.CONFLICT,"MEDIA_OPERATION_PENDING");
        Long previous=jdbc.queryForObject("select coalesce(max(generation),0) from media_storage_operation where media_id=?",Long.class,mediaId);
        long generation=Math.addExact(Objects.requireNonNull(previous),1L);
        UUID operation=UUID.randomUUID(), token=UUID.randomUUID(), staging=UUID.randomUUID();
        String key=row.getObjectKey();
        if(key==null)key="media/house-"+house+"/robot-"+robotId+"/media-"+mediaId+"/original";
        if(key.length()>512 || !key.matches("[A-Za-z0-9._/-]+") || key.startsWith("/") || key.contains("//") || java.util.Arrays.stream(key.split("/")).anyMatch(s->s.equals(".")||s.equals("..")))
            throw error(HttpStatus.CONFLICT,"MEDIA_OBJECT_KEY_INVALID");
        LocalDateTime now=LocalDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
            insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
            values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',?,?)
            """,operation,mediaId,generation,token,key,staging,now,now);
        if(!transitions.reserveUpload(mediaId,operation,generation,token,account,spoolBytes,maxFileBytes,now))
            throw error(HttpStatus.INSUFFICIENT_STORAGE,"MEDIA_QUOTA_UNAVAILABLE");
        return new Attempt(mediaId,operation,generation,token,staging,key);
    }

    /** Called after the servlet request has stopped parsing and MultipartFile cleanup has run. */
    public void finishRequest(Attempt attempt) throws IOException {
        Objects.requireNonNull(attempt);
        try {
        mutex.withLock(attempt.mediaId(),()->{
          try {
            var state=transaction.execute(tx->jdbc.queryForList("""
                select status from media_storage_operation
                where operation_id=? and media_id=? and generation=? and attempt_token=?
                  and operation_type='UPLOAD'
                """,attempt.operationId(),attempt.mediaId(),attempt.generation(),attempt.attemptToken()));
            if(state==null || state.size()!=1)throw new IllegalStateException("Admitted upload operation disappeared");
            String status=(String)state.get(0).get("status");
            LocalDateTime now=LocalDateTime.now(ZoneOffset.UTC);
            if("RECEIVING".equals(status)) {
                if(storage.exists(attempt.objectKey())) {
                    if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.markUploadConflict(
                            attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),now))))
                        throw new IllegalStateException("Unable to fence ambiguous RECEIVING upload");
                    return null;
                }
                storage.cleanup(attempt.stagingToken().toString());
                if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.abortReceivingUpload(
                        attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),now))))
                    throw new IllegalStateException("Unable to release failed upload reservation");
                return null;
            }
            if(Set.of("PREPARED","FINALIZED","ABORTED","CONFLICT").contains(status)) {
                if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.releaseUploadSpool(
                        attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),now))))
                    throw new IllegalStateException("Unable to release completed multipart spool reservation");
                return null;
            }
            throw new IllegalStateException("Unexpected upload operation state after request: "+status);
          } catch(IOException e) {
            throw new UncheckedIOException(e);
          }
        });
        } catch(UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"Không thể tiếp nhận upload media.");}
    private static LocalDateTime now(){return LocalDateTime.now(ZoneOffset.UTC);}
}
