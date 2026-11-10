package com.hsmibot.media.service;

import com.hsmibot.media.api.CaptureDtos.*;
import com.hsmibot.media.api.MediaResponse;
import com.hsmibot.media.entity.*;
import com.hsmibot.media.repository.*;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.house.service.*;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.PageRequest;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import static com.hsmibot.house.service.HouseAccess.error;

/** Durable HTTP work queue; no Mission, Step, automatic dispatch or Step timeout dependency. */
@Service @Transactional
public class CaptureRequestService {
    private final CaptureRequestRepository requests;
    private final MediaRepository media;
    private final RobotRepository robots;
    private final HouseAccess access;
    private final HousePolicyService policies;
    private final MqttSettings gateway;
    private final Clock clock;
    private final long maxBytes;
    private final Duration queueTtl;
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;

    public CaptureRequestService(CaptureRequestRepository requests,MediaRepository media,RobotRepository robots,
            HouseAccess access,HousePolicyService policies,MqttSettings gateway,Clock clock,
            @Value("${app.media.max-size:26214400}") long maxBytes,
            @Value("${app.media.capture.queue-ttl:PT24H}") Duration queueTtl) {
        this.requests=requests;this.media=media;this.robots=robots;this.access=access;
        this.policies=policies;this.gateway=gateway;this.clock=clock;this.maxBytes=maxBytes;
        if(queueTtl.compareTo(Duration.ofSeconds(1))<0 || queueTtl.compareTo(Duration.ofDays(30))>0)
            throw new IllegalArgumentException("Capture queue TTL must be 1 second to 30 days");
        this.queueTtl=queueTtl;
    }
    public View create(Long accountId,Long houseId,Long robotId,Create body) {
        access.lock(houseId);access.owner(accountId,houseId);
        Robot robot=robot(robotId,houseId);
        return reserve(robot,body,"USER",false);
    }
    public View createForGateway(Long robotId,Create body) {
        return reserve(gatewayRobot(robotId),body,"ROBOT",true);
    }
    public View get(Long accountId,Long houseId,Long robotId,UUID id) {
        policies.require(accountId,houseId,HousePolicyService.Permission.MEDIA);
        CaptureRequest request=requests.findById(id).orElseThrow(CaptureRequestService::missing);
        requireBinding(request,robotId,houseId);
        return view(request,false);
    }
    public CapturePage list(Long accountId,Long houseId,Long robotId,String mode,String status,LocalDateTime from,LocalDateTime to,String search,int page,int size) {
        policies.require(accountId,houseId,HousePolicyService.Permission.MEDIA);
        if(page<0 || size<1 || size>100)throw error(400,"INVALID_REQUEST","page >= 0; size 1..100.");
        String s = (search != null && !search.trim().isEmpty()) ? search.trim() : null;
        String m = (mode != null && !mode.trim().isEmpty()) ? mode.trim().toUpperCase() : null;
        String st = (status != null && !status.trim().isEmpty()) ? status.trim().toUpperCase() : null;
        org.springframework.data.domain.Page<CaptureRequest> found;
        if (s == null && m == null && st == null && from == null && to == null) {
            found = requests.findByHouseHouseIdAndRobotRobotIdOrderByCreatedAtDescRequestIdDesc(houseId, robotId, PageRequest.of(page, size));
        } else {
            found = requests.search(houseId, robotId, m, st, from, to, s, PageRequest.of(page, size));
        }
        List<CaptureRequest> content = found.getContent();
        Map<UUID, Media> mediaMap = content.isEmpty() ? Collections.emptyMap() :
                media.findByCaptureRequestIn(content).stream()
                        .filter(mr -> mr.getCaptureRequest() != null)
                        .collect(Collectors.toMap(mr -> mr.getCaptureRequest().getRequestId(), mr -> mr, (a, b) -> a));
        long total = found.getTotalElements();
        long fromIndex = total == 0 ? 0 : (long) page * size + 1;
        long toIndex = total == 0 ? 0 : Math.min((long) (page + 1) * size, total);
        return new CapturePage(content.stream().map(r -> viewWithMedia(r, mediaMap.get(r.getRequestId()), false)).toList(),
                page, size, total, found.getTotalPages(), fromIndex, toIndex);
    }
    public CapturePage list(Long accountId,Long houseId,Long robotId,int page,int size) {
        return list(accountId,houseId,robotId,null,null,null,null,null,page,size);
    }
    public List<View> pending(Long robotId) {
        Robot robot=gatewayRobot(robotId);
        return requests.pending(robotId,robot.getHouse().getHouseId(),now(),PageRequest.of(0,100)).stream()
                .map(r->view(r,true)).toList();
    }
    @Transactional(noRollbackFor=CaptureExpiredException.class)
    public View claim(Long robotId,UUID id) {
        Robot robot=gatewayRobot(robotId);CaptureRequest request=owned(robot,id);
        if(CaptureQueueExpiry.expire(request,now()) || "QUEUE_EXPIRED".equals(request.getCancellationReason()))
            throw new CaptureExpiredException();
        requireOpenMedia(request);
        if("QUEUED".equals(request.getStatus())) {
            request.setStatus("CAPTURING");request.setClaimToken(UUID.randomUUID());request.setUpdatedAt(now());
        } else if(!Set.of("CAPTURING","LOCAL_READY").contains(request.getStatus()))throw terminal();
        return view(request,true);
    }
    public View result(Long robotId,UUID id,Result result) {
        Robot robot=gatewayRobot(robotId);CaptureRequest request=owned(robot,id);
        requireOpenMedia(request);
        if(request.getClaimToken()==null || !request.getClaimToken().equals(result.claimToken()))
            throw error(409,"CAPTURE_CLAIM_MISMATCH","Capture claim token does not match.");
        boolean ready="LOCAL_READY".equals(result.status());
        if(!ready && !"FAILED".equals(result.status()))throw error(400,"INVALID_REQUEST","Invalid capture result.");
        if(ready) {
            Set<String> accepted="VIDEO".equals(request.getMode())?Set.of("video/mp4","video/webm"):Set.of("image/jpeg");
            if(result.mimeType()==null || !accepted.contains(result.mimeType()) || result.sizeBytes()==null
                    || result.sizeBytes()<=0 || result.sizeBytes()>maxBytes || result.sha256()==null
                    || !result.sha256().matches("[0-9a-f]{64}") || result.errorCode()!=null)
                throw error(400,"CAPTURE_MANIFEST_INVALID","Invalid local file evidence.");
            if("VIDEO".equals(request.getMode())) {
                if(result.durationSeconds()==null || !Double.isFinite(result.durationSeconds())
                        || result.durationSeconds()<=0 || result.durationSeconds()>request.getDurationSeconds()+1.0)
                    throw error(400,"CAPTURE_MANIFEST_INVALID","Invalid actual video duration.");
            } else if(result.durationSeconds()!=null)throw error(400,"CAPTURE_MANIFEST_INVALID","SNAPSHOT has no duration.");
        } else if(result.errorCode()==null || !result.errorCode().matches("[A-Z][A-Z0-9_]{0,79}")
                || result.mimeType()!=null || result.sizeBytes()!=null || result.sha256()!=null || result.durationSeconds()!=null)
            throw error(400,"INVALID_REQUEST","FAILED requires only an error code.");
        if(!"CAPTURING".equals(request.getStatus())) {
            if(!request.getStatus().equals(result.status()) || !Objects.equals(request.getLocalMimeType(),result.mimeType())
                    || !Objects.equals(request.getLocalSizeBytes(),result.sizeBytes())
                    || !Objects.equals(request.getLocalSha256(),result.sha256()) || !Objects.equals(request.getErrorCode(),result.errorCode())
                    || !Objects.equals(request.getLocalDurationSeconds(),result.durationSeconds()))
                throw error(409,"CAPTURE_RESULT_CONFLICT","Capture result is immutable.");
            return view(request,true);
        }
        request.setStatus(result.status());request.setLocalMimeType(result.mimeType());
        request.setLocalSizeBytes(result.sizeBytes());request.setLocalSha256(result.sha256());
        request.setLocalDurationSeconds(result.durationSeconds());
        request.setErrorCode(result.errorCode());request.setUpdatedAt(now());
        return view(request,true);
    }
    public View cancel(Long accountId,Long houseId,Long robotId,UUID id) {
        access.lock(houseId);access.owner(accountId,houseId);robot(robotId,houseId);
        CaptureRequest request=requests.lock(id).orElseThrow(CaptureRequestService::missing);
        requireBinding(request,robotId,houseId);
        if(CaptureQueueExpiry.expire(request,now()))return view(request,false);
        if("CANCELED".equals(request.getStatus()))return view(request,false);
        if(!"QUEUED".equals(request.getStatus()))throw error(409,"CAPTURE_ALREADY_CLAIMED","Cannot cancel a claimed capture through this API.");
        request.setStatus("CANCELED");request.setCancellationReason("USER_CANCELED");request.setUpdatedAt(now());
        return view(request,false);
    }
    private View reserve(Robot robot,Create body,String origin,boolean forGateway) {
        if(body.requestId()==null || !Set.of("SNAPSHOT","VIDEO").contains(Objects.toString(body.mode(),""))
                || ("SNAPSHOT".equals(body.mode()) && body.durationSeconds()!=null)
                || (body.durationSeconds()!=null && (body.durationSeconds()<1 || body.durationSeconds()>15)))
            throw error(400,"INVALID_REQUEST","Invalid capture mode/duration.");
        Integer duration="VIDEO".equals(body.mode())?Objects.requireNonNullElse(body.durationSeconds(),5):null;
        CaptureRequest existing=requests.findById(body.requestId()).orElse(null);
        if(existing!=null) {
            if(!existing.getRobot().getRobotId().equals(robot.getRobotId())
                    || !existing.getHouse().getHouseId().equals(robot.getHouse().getHouseId())
                    || !existing.getMode().equals(body.mode()) || !Objects.equals(existing.getDurationSeconds(),duration)
                    || !existing.getOrigin().equals(origin))
                throw error(409,"CAPTURE_REQUEST_CONFLICT","requestId is already bound to another capture.");
            return view(existing,forGateway);
        }
        CaptureRequest request=new CaptureRequest();request.setRequestId(body.requestId());request.setRobot(robot);
        request.setHouse(robot.getHouse());request.setMode(body.mode());request.setDurationSeconds(duration);
        request.setOrigin(origin);request.setStatus("QUEUED");request.setCreatedAt(now());request.setUpdatedAt(now());
        request.setQueueExpiresAt(request.getCreatedAt().plus(queueTtl).truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        requests.saveAndFlush(request);
        Media row=new Media();row.setCaptureRequest(request);row.setMediaType("VIDEO".equals(body.mode())?"VIDEO":"IMAGE");
        row.setFileName("VIDEO".equals(body.mode())?"capture.mp4":"capture.jpg");
        row.setMediaSource(MediaRetentionPolicy.USER_REQUEST);row.setUploadStatus("PENDING");row.setUploadAttempt(0);
        row.setCreatedAt(now());media.saveAndFlush(row);
        return view(request,forGateway);
    }
    private Robot gatewayRobot(Long id) {
        if(id==null || !id.equals(gateway.getRobotDatabaseId()))throw error(403,"GATEWAY_ROBOT_MISMATCH","Robot is not mapped to this Gateway.");
        Robot observed=robots.findById(id).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot not found."));
        if(observed.getHouse()==null)throw error(409,"ROBOT_HOUSE_UNRESOLVED","Robot has no House.");
        Long house=observed.getHouse().getHouseId();
        if(!"ACTIVE".equals(access.lock(house).getStatus()))throw error(409,"HOUSE_INACTIVE","House is not active.");
        return robot(id,house);
    }
    private Robot robot(Long id,Long house) {
        Robot robot=robots.lock(id).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot not found."));
        entityManager.refresh(robot,jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if(robot.getHouse()==null || !house.equals(robot.getHouse().getHouseId()))throw error(404,"ROBOT_NOT_FOUND","Robot not found in House.");
        return robot;
    }
    private CaptureRequest owned(Robot robot,UUID id) {
        CaptureRequest request=requests.lock(id).orElseThrow(CaptureRequestService::missing);
        requireBinding(request,robot.getRobotId(),robot.getHouse().getHouseId());return request;
    }
    private void requireBinding(CaptureRequest request,Long robot,Long house) {
        if(!request.getRobot().getRobotId().equals(robot) || !request.getHouse().getHouseId().equals(house))throw missing();
    }
    private Media row(CaptureRequest request) {return media.findByCaptureRequestRequestId(request.getRequestId()).orElseThrow(CaptureRequestService::missing);}
    private void requireOpenMedia(CaptureRequest request) {
        Media current=media.lockById(row(request).getMediaId()).orElseThrow(CaptureRequestService::missing);
        entityManager.refresh(current,jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if("DELETED".equals(current.getUploadStatus()))throw error(409,"MEDIA_DELETED","Media has been deleted.");
    }
    private View viewWithMedia(CaptureRequest r, Media mediaRow, boolean forGateway) {
        boolean expired = CaptureQueueExpiry.isExpired(r, now());
        Media m = mediaRow != null ? mediaRow : media.findByCaptureRequestRequestId(r.getRequestId()).orElse(null);
        MediaResponse mediaResponse = m != null ? MediaResponse.from(m) : null;
        return new View(r.getRequestId(), r.getHouse().getHouseId(), r.getRobot().getRobotId(), r.getMode(),
                r.getDurationSeconds(), r.getOrigin(), expired ? "CANCELED" : r.getStatus(), forGateway ? r.getClaimToken() : null,
                r.getErrorCode(), "LOCAL_READY".equals(r.getStatus()) ? new CaptureLocalManifest(
                        r.getLocalMimeType(), r.getLocalSizeBytes(), r.getLocalSha256(), r.getLocalDurationSeconds()) : null,
                r.getCreatedAt(), expired ? r.getQueueExpiresAt() : r.getUpdatedAt(), r.getQueueExpiresAt(),
                expired ? "QUEUE_EXPIRED" : r.getCancellationReason(), mediaResponse);
    }
    private View view(CaptureRequest r,boolean forGateway) {
        boolean expired=CaptureQueueExpiry.isExpired(r,now());
        Media m = media.findByCaptureRequestRequestId(r.getRequestId()).orElse(null);
        MediaResponse mediaResponse = m != null ? MediaResponse.from(m) : null;
        return new View(r.getRequestId(),r.getHouse().getHouseId(),r.getRobot().getRobotId(),r.getMode(),
                r.getDurationSeconds(),r.getOrigin(),expired?"CANCELED":r.getStatus(),forGateway?r.getClaimToken():null,
                r.getErrorCode(),"LOCAL_READY".equals(r.getStatus())?new CaptureLocalManifest(
                        r.getLocalMimeType(),r.getLocalSizeBytes(),r.getLocalSha256(),r.getLocalDurationSeconds()):null,
                r.getCreatedAt(),expired?r.getQueueExpiresAt():r.getUpdatedAt(),r.getQueueExpiresAt(),
                expired?"QUEUE_EXPIRED":r.getCancellationReason(),mediaResponse);
    }
    /** Commit only the queued expiry, even though the HTTP claim is rejected. */
    public static final class CaptureExpiredException extends com.hsmibot.common.api.ApiException {
        public CaptureExpiredException(){super(org.springframework.http.HttpStatus.CONFLICT,"CAPTURE_EXPIRED","Capture queue deadline has passed.");}
    }
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);}
    private static com.hsmibot.common.api.ApiException missing(){return error(404,"CAPTURE_NOT_FOUND","Capture request not found.");}
    private static com.hsmibot.common.api.ApiException terminal(){return error(409,"CAPTURE_TERMINAL","Capture is terminal.");}
}

