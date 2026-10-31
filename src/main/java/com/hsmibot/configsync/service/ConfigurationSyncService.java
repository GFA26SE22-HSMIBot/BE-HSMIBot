package com.hsmibot.configsync.service;

import com.hsmibot.configsync.api.ConfigurationSyncDtos.*;
import com.hsmibot.configsync.entity.ConfigurationSyncRequest;
import com.hsmibot.configsync.repository.ConfigurationSyncRepository;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** House -> Robot lock order shared with Mission admission. Only explicit requests can be applied. */
@Service @RequiredArgsConstructor @Transactional
public class ConfigurationSyncService {
    public static final List<String> PENDING=List.of("PENDING_SYNC","DEFERRED","SYNCING");
    public static final List<String> BUSY=List.of("RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING");
    private final HouseAccess access;
    private final RobotRepository robots;
    private final MissionRepository missions;
    private final ConfigurationSyncRepository requests;
    private final ConfigurationDocuments documents;
    private final RobotTelemetryService telemetry;
    private final MqttSettings mqtt;
    private final JsonMapper json;
    private final Clock clock;

    private Robot lock(Long robotId) {
        var row=robots.findById(robotId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Không tìm thấy Robot."));
        if(row.getHouse()==null)throw error(409,"ROBOT_HOUSE_REQUIRED","Robot chưa thuộc House.");
        access.lock(row.getHouse().getHouseId());
        return robots.lock(robotId).orElseThrow();
    }
    private Robot scoped(Long account,Long house,Long id,boolean owner) {
        access.lock(house); if(owner)access.owner(account,house);else access.member(account,house);
        if(robots.findByRobotIdAndHouseHouseId(id,house).isEmpty())throw error(404,"ROBOT_NOT_FOUND","Robot không thuộc House.");
        return robots.lock(id).orElseThrow();
    }
    private Robot gateway(Long id) {
        if(!Objects.equals(id,mqtt.getRobotDatabaseId()))throw error(403,"GATEWAY_ROBOT_MISMATCH","Robot không thuộc Gateway đã cấu hình.");
        return lock(id);
    }
    private RobotMap map(Robot robot) {
        var map=robot.getCurrentMap();
        if(map==null||!"READY".equals(map.getStatus())||!Objects.equals(map.getHouse().getHouseId(),robot.getHouse().getHouseId()))
            throw error(409,"ROBOT_MAP_UNAVAILABLE","Robot cần Map READY thuộc đúng House.");
        return map;
    }
    private Optional<ConfigurationSyncRequest> pending(Long id) {
        var all=requests.findByRobotRobotIdAndStatusInOrderById(id,PENDING);
        if(all.size()>1)throw error(409,"CONFIG_SYNC_CONFLICT","Robot có nhiều yêu cầu pending; cần đối soát.");
        return all.stream().findFirst();
    }
    public Status status(Long account,Long house,Long robotId) {return status(scoped(account,house,robotId,false));}
    private Status status(Robot robot) {
        var map=map(robot);var last=requests.findFirstByRobotRobotIdOrderByIdDesc(robot.getRobotId()).orElse(null);
        boolean online=telemetry.recentlyOnline(robot.getRobotId());
        String phase=last==null?null:last.getStatus();
        boolean sameMap=robot.getAppliedConfigurationRequestId()!=null&&requests.findByRequestIdAndRobotRobotId(robot.getAppliedConfigurationRequestId(),robot.getRobotId())
            .map(r->Objects.equals(r.getMapId(),map.getMapId())).orElse(false);
        String state=sameMap&&Objects.equals(robot.getAppliedConfigurationVersion(),map.getConfigurationVersion())?"APPLIED":"PENDING_SYNC";
        if(last!=null&&PENDING.contains(phase))state="PENDING_SYNC".equals(phase)&&!online?"ROBOT_OFFLINE":phase;
        else if(last!=null&&Set.of("SYNC_FAILED","MAP_MISMATCH").contains(phase))state=phase;
        return new Status(robot.getRobotId(),map.getMapId(),map.getMapName(),map.getConfigurationVersion(),robot.getAppliedConfigurationVersion(),state,
            last==null?null:last.getRequestId(),last!=null&&PENDING.contains(phase)?last.getRequestId():null,phase,
            robot.getConfigurationSyncedAt(),last==null?null:last.getErrorCode(),online);
    }
    public Status request(Long account,Long house,Long robotId) {
        var robot=scoped(account,house,robotId,true);var map=map(robot);
        if(!Objects.equals(robotId,mqtt.getRobotDatabaseId()))throw error(409,"CONFIG_SYNC_UNAVAILABLE","Chưa ánh xạ Robot với MQTT Gateway.");
        // A repeated click reuses the durable pending request. A later terminal retry gets a new UUID, not a new data version.
        if(pending(robotId).isPresent())return status(robot);
        var definition=documents.snapshotDefinition(map);
        String id=UUID.randomUUID().toString();
        var snapshot=new LinkedHashMap<String,Object>();
        snapshot.put("schemaVersion",1);snapshot.put("requestId",id);snapshot.put("robotId",robotId);
        snapshot.put("configVersion",map.getConfigurationVersion());snapshot.put("mapId",map.getMapId());snapshot.put("mapName",map.getMapName());
        snapshot.put("generatedAt",clock.instant().toString());snapshot.put("configurationHash",ConfigurationDocuments.sha(documents.encode(definition)));
        snapshot.put("configuration",definition);
        String raw=documents.encode(snapshot);
        if(raw.getBytes(StandardCharsets.UTF_8).length>2*1024*1024)throw error(409,"CONFIG_SNAPSHOT_TOO_LARGE","Snapshot vượt 2 MiB.");
        var r=new ConfigurationSyncRequest();r.setRequestId(id);r.setRobot(robot);r.setMapId(map.getMapId());r.setConfigVersion(map.getConfigurationVersion());
        r.setConfigurationHash((String)snapshot.get("configurationHash"));r.setSnapshotJson(raw);r.setSnapshotSha256(ConfigurationDocuments.sha(raw));
        r.setCreatedByAccountId(account);r.setCreatedAt(clock.instant());r.setStatus("PENDING_SYNC");requests.saveAndFlush(r);
        return status(robot);
    }
    private ConfigurationSyncRequest request(Robot robot,String requestId) {
        return requests.findByRequestIdAndRobotRobotId(requestId,robot.getRobotId()).orElseThrow(()->error(404,"CONFIG_SYNC_REQUEST_NOT_FOUND","Không có yêu cầu của Robot này."));
    }
    private Pending view(ConfigurationSyncRequest r){return new Pending(1,r.getRobot().getRobotId(),r.getRequestId(),r.getConfigVersion(),r.getSnapshotSha256(),r.getStatus());}
    public Pending pendingForGateway(Long robotId){var robot=gateway(robotId);return pending(robot.getRobotId()).map(this::view).orElse(null);}
    public Pending claim(Long robotId,String id) {
        var robot=gateway(robotId);var r=request(robot,id);
        if(!PENDING.contains(r.getStatus()))return view(r);
        if(missions.existsByRobotRobotIdAndStatusIn(robotId,BUSY)){r.setStatus("DEFERRED");return view(r);}
        if(!Objects.equals(map(robot).getMapId(),r.getMapId()))throw error(409,"MAP_MISMATCH","Map đang gán khác snapshot yêu cầu.");
        r.setStatus("SYNCING");return view(r);
    }
    public String snapshot(Long robotId,String id) {
        var robot=gateway(robotId);var r=request(robot,id);
        if(!PENDING.contains(r.getStatus()))throw error(409,"CONFIG_SYNC_REQUEST_TERMINAL","Yêu cầu đã terminal; không tải lại cấu hình mới.");
        return r.getSnapshotJson();
    }
    public Receipt acknowledge(Long robotId,String id,Ack ack) {
        var robot=gateway(robotId);var r=request(robot,id);
        if(!Objects.equals(robotId,ack.robotId())||!Objects.equals(id,ack.requestId())||r.getConfigVersion()!=ack.configVersion()
            ||!Objects.equals(r.getSnapshotSha256(),ack.snapshotSha256()))throw error(409,"CONFIG_SYNC_ACK_MISMATCH","ACK không khớp yêu cầu/version/hash.");
        String fingerprint=ConfigurationDocuments.sha(documents.encode(ack));
        if(!PENDING.contains(r.getStatus())) {
            if(!Objects.equals(r.getAckFingerprint(),fingerprint))throw error(409,"CONFIG_SYNC_ACK_CONFLICT","ACK terminal xung đột.");
            return new Receipt(id,r.getStatus(),robot.getAppliedConfigurationVersion());
        }
        if("DEFERRED".equals(ack.status())) {
            reportActualVersion(robot,ack.appliedVersion());
            r.setStatus("DEFERRED");return new Receipt(id,r.getStatus(),robot.getAppliedConfigurationVersion());
        }
        if("APPLIED".equals(ack.status())) {
            if(!"SYNCING".equals(r.getStatus())||!Objects.equals(ack.appliedVersion(),r.getConfigVersion())||ack.errorCode()!=null)
                throw error(409,"CONFIG_SYNC_ACK_MISMATCH","APPLIED cần claim idle và đúng appliedVersion.");
            if(missions.existsByRobotRobotIdAndStatusIn(robotId,BUSY))throw error(409,"ROBOT_BUSY","Mission hoạt động không cho phép ACK áp dụng.");
            if(!Objects.equals(map(robot).getMapId(),r.getMapId()))throw error(409,"MAP_MISMATCH","Map hiện tại khác snapshot đã claim.");
            robot.setAppliedConfigurationVersion(r.getConfigVersion());robot.setAppliedConfigurationHash(r.getConfigurationHash());
            robot.setAppliedConfigurationRequestId(id);robot.setConfigurationSyncedAt(clock.instant());
        } else {
            if(ack.errorCode()==null)throw error(409,"CONFIG_SYNC_ACK_MISMATCH","ACK lỗi cần errorCode và version LKG thật.");
            reportActualVersion(robot,ack.appliedVersion());
        }
        r.setStatus(ack.status());r.setErrorCode(ack.errorCode());r.setCompletedAt(clock.instant());r.setAckFingerprint(fingerprint);
        return new Receipt(id,r.getStatus(),robot.getAppliedConfigurationVersion());
    }
    private void reportActualVersion(Robot robot,Long reported) {
        if(reported==null) {
            // A lost/invalid local store has no active consumer. Never keep claiming an old version is applied.
            robot.setAppliedConfigurationVersion(null);robot.setAppliedConfigurationHash(null);robot.setAppliedConfigurationRequestId(null);
        } else if(!Objects.equals(reported,robot.getAppliedConfigurationVersion()))
            throw error(409,"CONFIG_APPLIED_VERSION_MISMATCH","Version LKG chưa được Backend xác nhận.");
    }
    /** Called while the Mission already owns House/Robot locks. This fence also protects queued starts. */
    public void requireIdleConfiguration(Long robotId) {
        if(pending(robotId).filter(r->"SYNCING".equals(r.getStatus())).isPresent())throw error(409,"CONFIG_SYNC_IN_PROGRESS","Robot đang áp dụng cấu hình; thử lại sau ACK.");
    }
    public void freezeForNavigation(Mission mission) {
        var robot=mission.getRobot();var map=map(robot);requireIdleConfiguration(robot.getRobotId());
        if(!Objects.equals(robot.getAppliedConfigurationVersion(),map.getConfigurationVersion())||robot.getAppliedConfigurationRequestId()==null)
            throw error(409,"ROBOT_CONFIGURATION_NOT_APPLIED","Cấu hình Robot chưa khớp Backend; OWNER cần Sync Now.");
        var applied=request(robot,robot.getAppliedConfigurationRequestId());
        if(!"APPLIED".equals(applied.getStatus())||!Objects.equals(applied.getMapId(),map.getMapId()))throw error(409,"MAP_MISMATCH","Cấu hình đã áp dụng không thuộc Map hiện tại.");
        var document=json.readValue(applied.getSnapshotJson(),new TypeReference<Map<String,Object>>(){});
        var snapshot=new LinkedHashMap<String,Object>(mission.getExecutionSnapshot());snapshot.put("robotConfiguration",document);
        mission.setExecutionSnapshot(snapshot);
    }
    @SuppressWarnings("unchecked") public Map<String,Object> endpoint(Mission mission,String key) {
        Object snapshot=mission.getExecutionSnapshot().get("robotConfiguration");
        if(!(snapshot instanceof Map<?,?> root)||!(root.get("configuration") instanceof Map<?,?> config)||!(config.get("endpoints") instanceof List<?> list))
            throw error(409,"ROBOT_CONFIGURATION_NOT_APPLIED","Mission thiếu cấu hình Robot bất biến.");
        return list.stream().filter(x->x instanceof Map<?,?> e&&Objects.equals(e.get("key"),key)&&Boolean.TRUE.equals(e.get("enabled")))
            .map(x->(Map<String,Object>)x).findFirst().orElseThrow(()->error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không ACTIVE trong cấu hình Mission đã áp dụng."));
    }
    public List<Pending> notifications() {
        if(mqtt.getRobotDatabaseId()==null)return List.of();
        lock(mqtt.getRobotDatabaseId()); // Serialize notification bookkeeping with claim/ACK; no stale entity overwrite.
        var now=clock.instant();
        return requests.findByRobotRobotIdAndStatusInOrderById(mqtt.getRobotDatabaseId(),PENDING).stream()
            .filter(r->r.getLastNotifiedAt()==null||r.getLastNotifiedAt().isBefore(now.minusSeconds(5)))
            .map(r->{r.setLastNotifiedAt(now);return view(r);}).toList();
    }
}
