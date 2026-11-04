package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Transaction-only admission foundation. Not wired to the legacy multipart upload path. */
@Service
public class MediaUploadAdmission {
    public record Attempt(long mediaId, UUID operationId, long generation, UUID attemptToken, UUID stagingToken, String objectKey) {}
    private final MediaRepository media;
    private final MediaOperationLock mutex;
    private final MediaStorageOperationTransitions transitions;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final long maxFileBytes, spoolBytes;
    private final String account;

    public MediaUploadAdmission(MediaRepository media, MediaOperationLock mutex, MediaStorageOperationTransitions transitions,
            JdbcTemplate jdbc, PlatformTransactionManager manager,
            @Value("${app.media.max-size:26214400}") long maxFileBytes,
            @Value("${app.media.admission-spool-reserve-bytes:28311552}") long spoolBytes,
            @Value("${app.media.quota-account:vps}") String account) {
        if(maxFileBytes<=0 || spoolBytes<maxFileBytes || account==null || account.isBlank() || account.length()>64)
            throw new IllegalArgumentException("Invalid upload admission configuration");
        this.media=media;this.mutex=mutex;this.transitions=transitions;this.jdbc=jdbc;this.transaction=new TransactionTemplate(manager);
        this.maxFileBytes=maxFileBytes;this.spoolBytes=spoolBytes;this.account=account;
    }

    /** The gateway key must already have been authenticated by the caller. */
    public Attempt admit(long robotId,long mediaId) {
        if(robotId<=0 || mediaId<=0)throw error(HttpStatus.BAD_REQUEST,"INVALID_REQUEST");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Admission must acquire mutex before starting transaction");
        return mutex.withLock(mediaId,()->Objects.requireNonNull(transaction.execute(status->admitLocked(robotId,mediaId))));
    }

    private Attempt admitLocked(long robotId,long mediaId) {
        Media row=media.lockById(mediaId).orElseThrow(()->error(HttpStatus.NOT_FOUND,"MEDIA_NOT_FOUND"));
        Robot robot=row.getMissionEvent()==null?null:row.getMissionEvent().getRobot();
        if(robot==null && row.getMissionEvent()!=null && row.getMissionEvent().getMission()!=null)robot=row.getMissionEvent().getMission().getRobot();
        if(robot==null && row.getAlert()!=null && row.getAlert().getMissionEvent()!=null){
            var event=row.getAlert().getMissionEvent();robot=event.getRobot()!=null?event.getRobot():event.getMission()==null?null:event.getMission().getRobot();
        }
        if(robot==null || !Objects.equals(robot.getRobotId(),robotId))throw error(HttpStatus.FORBIDDEN,"MEDIA_ROBOT_MISMATCH");
        Long house=row.getAlert()!=null && row.getAlert().getHouse()!=null?row.getAlert().getHouse().getHouseId():robot.getHouse()==null?null:robot.getHouse().getHouseId();
        if(house==null)throw error(HttpStatus.FORBIDDEN,"MEDIA_ASSOCIATION_INVALID");
        String state=Objects.requireNonNullElse(row.getUploadStatus(),"PENDING");
        if(!Set.of("PENDING","UPLOADING","FAILED").contains(state))throw error(HttpStatus.CONFLICT,"MEDIA_NOT_ADMISSIBLE");
        var legacy=jdbc.queryForList("select status from media_upload_intent where media_id=? for update",String.class,mediaId);
        if(legacy.stream().anyMatch(s->!"FINALIZED".equals(s)))throw error(HttpStatus.CONFLICT,"MEDIA_OPERATION_PENDING");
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

    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"Không thể tiếp nhận upload media.");}
}
