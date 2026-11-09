package com.hsmibot.mission.execution;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;

/**
 * Legacy persisted snapshots only. CAPTURE_MEDIA is no longer configurable or accepted for new Missions.
 * Robot takes a snapshot or a short video and uploads it through /api/gateway/robots/{id}/media/{mediaId}/upload.
 * The Mission Event and PENDING Media row are reserved at dispatch so the upload is bound to this step; the step
 * succeeds only after the Robot reports the upload AVAILABLE for that media_id.
 */
@Component @RequiredArgsConstructor
public class CaptureMediaHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","mode","durationSeconds");
    private static final Set<String> MODES=Set.of("SNAPSHOT","VIDEO");
    static final int DEFAULT_VIDEO_SECONDS=5, MAX_VIDEO_SECONDS=15;
    private final MissionEventRepository events;
    private final MediaRepository media;
    private final JsonMapper json;
    private final Clock clock;
    public String type(){return "EXECUTE_ACTION";}
    public String action(){return "CAPTURE_MEDIA";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        if(!(c.get("mode") instanceof String mode)||!MODES.contains(mode))problems.add("mode phải là SNAPSHOT hoặc VIDEO (STREAM chưa hỗ trợ trong Mission).");
        else if("VIDEO".equals(mode))StepChecks.integer(c,"durationSeconds",1,MAX_VIDEO_SECONDS,false,problems);
        else if(c.containsKey("durationSeconds"))problems.add("durationSeconds chỉ dùng cho VIDEO.");
        return problems;
    }
    public Command command(Mission mission,StepView step){return command(step,0);}
    public Command prepare(Mission mission,MissionStep missionStep,StepView step){
        boolean video=video(step);String key="mission-step:"+missionStep.getMissionStepId()+":media";
        var now=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);
        var event=events.findByIdempotencyKey(key).orElseGet(()->events.save(StepChecks.event(missionStep,"MEDIA_CAPTURED","INFO",
            video?"Video từ robot":"Ảnh từ robot","Robot ghi lại "+(video?"video":"ảnh")+" trong Mission.",key,now)));
        var reserved=media.findByMissionEventMissionEventId(event.getMissionEventId()).stream().findFirst().orElseGet(()->{
            var m=new Media();m.setMissionEvent(event);m.setMediaType(video?"VIDEO":"IMAGE");
            m.setFileName(video?"capture.mp4":"capture.jpg");m.setMimeType(video?"video/mp4":"image/jpeg");
            m.setUploadStatus("PENDING");m.setUploadAttempt(0);m.setCreatedAt(now);
            m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.USER_REQUEST); // an explicit capture step: never auto-deleted
            return media.save(m);
        });
        return command(step,reserved.getMediaId());
    }
    private static boolean video(StepView step){return "VIDEO".equals(StepChecks.config(step).get("mode"));}
    private Command command(StepView step,long mediaId){
        var input=json.createObjectNode();boolean video=video(step);
        input.put("mode",video?"VIDEO":"SNAPSHOT");
        if(mediaId>0)input.put("media_id",mediaId);
        int seconds=video&&StepChecks.config(step).get("durationSeconds") instanceof Number n?n.intValue():DEFAULT_VIDEO_SECONDS;
        if(video)input.put("duration_seconds",seconds);
        // Capture plus a bounded upload with 3 attempts (same budget as the Robot); expiry adds transit margin.
        int timeout=video?seconds+75:45;
        return new Command(input.toString(),timeout,timeout+15L,false);
    }
}
