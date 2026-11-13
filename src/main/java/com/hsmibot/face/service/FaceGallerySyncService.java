package com.hsmibot.face.service;

import com.hsmibot.face.dto.FaceGalleryDtos.*;
import com.hsmibot.face.repository.FaceImageRepository;
import com.hsmibot.face.repository.FaceGallerySyncAckRepository;
import com.hsmibot.face.entity.FaceGallerySyncAck;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import jakarta.persistence.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.time.Instant;
import static com.hsmibot.house.service.HouseAccess.error;

/** Authenticated full snapshots. No public paths, embedding export or enrollment from camera evidence. */
@Service @Transactional
public class FaceGallerySyncService {
    private final FaceImageRepository images;
    private final PrivateFaceStorage storage;
    private final RobotRepository robots;
    private final HouseAccess access;
    private final MqttSettings gateway;
    private final FaceGallerySyncAckRepository acknowledgements;
    @PersistenceContext private EntityManager entityManager;
    public FaceGallerySyncService(FaceImageRepository images,PrivateFaceStorage storage,
            RobotRepository robots,HouseAccess access,MqttSettings gateway,FaceGallerySyncAckRepository acknowledgements) {
        this.images=images;this.storage=storage;this.robots=robots;this.access=access;this.gateway=gateway;
        this.acknowledgements=acknowledgements;
    }
    private Robot scope(Long id) {
        if(id==null||!id.equals(gateway.getRobotDatabaseId()))throw error(403,"GATEWAY_ROBOT_MISMATCH","Robot is not mapped to this Gateway.");
        var observed=robots.findById(id).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot not found."));
        if(observed.getHouse()==null)throw error(409,"ROBOT_HOUSE_UNRESOLVED","Robot has no House.");
        Long house=observed.getHouse().getHouseId();
        if(!"ACTIVE".equals(access.lock(house).getStatus()))throw error(409,"HOUSE_INACTIVE","House is not active.");
        var robot=robots.lock(id).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot not found."));
        entityManager.refresh(robot,LockModeType.PESSIMISTIC_WRITE);
        if(robot.getHouse()==null||!house.equals(robot.getHouse().getHouseId()))throw error(409,"FACE_GALLERY_CHANGED","Robot ownership changed; fetch a new manifest.");
        return robot;
    }
    public Manifest manifest(Long robotId) {return snapshot(scope(robotId),null).manifest();}
    public void report(Long robotId,SyncReport report) {
        if(report==null||report.houseId()==null||report.houseId()<=0||report.version()==null
            ||!report.version().matches("[0-9a-f]{64}")||report.state()==null
            ||!Set.of("IMAGES_READY","READY","ERROR").contains(report.state())
            ||report.imageCount()==null||report.imageCount()<0||report.imageCount()>500
            ||(report.modelFingerprint()!=null&&!report.modelFingerprint().matches("[0-9a-f]{64}"))
            ||("READY".equals(report.state())&&report.modelFingerprint()==null)
            ||("ERROR".equals(report.state())?(report.errorCode()==null
                ||!Set.of("AI_PROCESSING_FAILED","LOCAL_STORAGE_FAILED").contains(report.errorCode())):report.errorCode()!=null))
            throw error(400,"INVALID_REQUEST","Invalid gallery sync report.");
        var desired=snapshot(scope(robotId),null).manifest();
        if(!desired.houseId().equals(report.houseId())||!desired.version().equals(report.version())
                ||desired.images().size()!=report.imageCount())
            throw error(409,"FACE_GALLERY_CHANGED","Gallery changed; fetch a new manifest.");
        var ack=acknowledgements.findById(robotId).orElseGet(FaceGallerySyncAck::new);
        ack.setRobotId(robotId);ack.setHouseId(report.houseId());ack.setGalleryVersion(report.version());
        ack.setState(report.state());ack.setImageCount(report.imageCount());ack.setModelFingerprint(report.modelFingerprint());
        ack.setErrorCode(report.errorCode());ack.setReportedAt(Instant.now());acknowledgements.save(ack);
    }
    public List<SyncStatus> status(Long accountId,Long houseId) {
        access.lock(houseId);access.member(accountId,houseId);
        var result=new ArrayList<SyncStatus>();
        for(var observed:robots.findByHouseHouseIdOrderByRobotId(houseId)) {
            var robot=robots.lock(observed.getRobotId()).orElseThrow();
            entityManager.refresh(robot,LockModeType.PESSIMISTIC_WRITE);
            if(robot.getHouse()==null||!houseId.equals(robot.getHouse().getHouseId()))continue;
            var desired=snapshot(robot,null).manifest();
            var ack=acknowledgements.findById(robot.getRobotId()).filter(a->houseId.equals(a.getHouseId())).orElse(null);
            String state="PENDING";
            if(ack!=null&&desired.version().equals(ack.getGalleryVersion())) {
                state=ack.getReportedAt().isBefore(Instant.now().minusSeconds(90))?"STALE":
                    "READY".equals(ack.getState())?"SYNCED":ack.getState();
            }
            result.add(new SyncStatus(robot.getRobotId(),houseId,state,desired.version(),
                ack==null?null:ack.getGalleryVersion(),desired.images().size(),
                ack==null?null:ack.getModelFingerprint(),ack==null?null:ack.getErrorCode(),ack==null?null:ack.getReportedAt()));
        }
        return List.copyOf(result);
    }
    public record Download(byte[] bytes,String contentType,String fileName,String sha256) {}
    private record Snapshot(Manifest manifest,Download selected) {}
    public Download download(Long robotId,Long imageId,String version) {
        if(imageId==null||imageId<=0||version==null||!version.matches("[0-9a-f]{64}"))
            throw error(400,"INVALID_REQUEST","Positive image ID and 64-character lowercase version required.");
        var snapshot=snapshot(scope(robotId),imageId);
        if(!snapshot.manifest().version().equals(version))throw error(409,"FACE_GALLERY_CHANGED","Gallery changed; fetch a new manifest.");
        if(snapshot.selected()==null)throw error(404,"FACE_IMAGE_NOT_FOUND","Image is not in the active Robot gallery.");
        return snapshot.selected();
    }
    private Snapshot snapshot(Robot robot,Long selectedId) {
        Long house=robot.getHouse().getHouseId();
        var registered=images.galleryImages(house);
        if(registered.size()>500)throw error(409,"FACE_GALLERY_TOO_LARGE","Gallery exceeds the bounded snapshot limit of 500 images.");
        var result=new ArrayList<Image>();Download selected=null;
        var canonical=new StringBuilder("face-gallery-v1|").append(robot.getRobotId()).append('|').append(house).append('\n');
        for(var image:registered) {
            if(image.getProfile().isRequiresOwnerActivation())continue;
            byte[] bytes=storage.read(image.getStorageKey());
            if(bytes.length!=image.getSizeBytes()||bytes.length==0)
                throw error(503,"FACE_STORAGE_UNAVAILABLE","Registered image evidence does not match storage.");
            String type=image.getContentType();
            if(!Set.of("image/jpeg","image/png").contains(type))throw error(503,"FACE_STORAGE_UNAVAILABLE","Invalid registered image type.");
            String hash=sha256(bytes);Long member=image.getProfile().getHouseMember().getHouseMemberId();
            String name="house-"+house+"_member-"+member+"_profile-"+image.getProfile().getFaceProfileId()
                +"_image-"+image.getImageId()+"_"+hash+(type.equals("image/png")?".png":".jpg");
            var entry=new Image(image.getImageId(),image.getProfile().getFaceProfileId(),member,name,type,
                bytes.length,hash,image.getWidth(),image.getHeight());result.add(entry);
            canonical.append(name).append('|').append(type).append('|').append(bytes.length).append('|')
                .append(image.getWidth()).append('|').append(image.getHeight()).append('\n');
            if(image.getImageId().equals(selectedId))selected=new Download(bytes,type,name,hash);
        }
        return new Snapshot(new Manifest(1,robot.getRobotId(),house,sha256(canonical.toString().getBytes(StandardCharsets.UTF_8)),List.copyOf(result)),selected);
    }
    private static String sha256(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
}
