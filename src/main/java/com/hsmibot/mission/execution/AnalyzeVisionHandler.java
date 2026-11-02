package com.hsmibot.mission.execution;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttContract;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Robot reads the latest Vision Worker result; FACE_RECOGNITION is experimental and never liveness-verified.
 * PERSON_DETECTION with {@code onDetect} also captures BEST_SHOT evidence in the same step: the Robot waits for a
 * person, picks the frames with the clearest faces and uploads them to Media rows reserved here at dispatch.
 * Identity is decided by the Backend afterwards (FaceEvidenceAnalysisWorker), never by the Robot.
 */
@Component
public class AnalyzeVisionHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","mode","minConfidence","maxAgeSeconds","onDetect");
    private static final Set<String> ON_DETECT_KEYS=Set.of("captureEvidence","captureMode","durationSeconds","maxImages","upload");
    private static final Set<String> CONFIDENCE_MODES=Set.of("PERSON_DETECTION","FACE_DETECTION");
    static final int DEFAULT_CAPTURE_SECONDS=4, MAX_CAPTURE_SECONDS=10, DEFAULT_IMAGES=3, MAX_IMAGES=3;
    /** Capture window plus a bounded upload of every selected JPEG; the Gateway uses the same allowance. */
    static final int EVIDENCE_UPLOAD_SECONDS=40;
    private final MissionEventRepository events;
    private final MediaRepository media;
    private final JsonMapper json;
    private final Clock clock;
    /** Same switch as the FaceEvidenceAnalysisWorker poller: without it uploaded evidence would never be analyzed. */
    private final boolean analysisEnabled;
    public AnalyzeVisionHandler(MissionEventRepository events,MediaRepository media,JsonMapper json,Clock clock,
            @Value("${app.face.analysis.enabled:true}") boolean analysisEnabled){
        this.events=events;this.media=media;this.json=json;this.clock=clock;this.analysisEnabled=analysisEnabled;
    }
    public String type(){return "SENSE_AND_DETECT";}
    public String action(){return "ANALYZE_VISION";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        var mode=StepChecks.text(c,"mode",32,true,problems);
        if(mode!=null&&!MqttContract.VISION_MODES.contains(mode))problems.add("mode phải là một trong "+new TreeSet<>(MqttContract.VISION_MODES)+".");
        if(c.containsKey("minConfidence")){
            if(mode!=null&&!CONFIDENCE_MODES.contains(mode))problems.add("minConfidence chỉ dùng cho PERSON_DETECTION hoặc FACE_DETECTION.");
            else if(!(c.get("minConfidence") instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<0||n.doubleValue()>1)problems.add("minConfidence phải trong khoảng 0..1.");
        }
        StepChecks.integer(c,"maxAgeSeconds",1,10,false,problems);
        if(c.containsKey("onDetect"))validateOnDetect(mode,c.get("onDetect"),problems);
        return problems;
    }
    private static void validateOnDetect(String mode,Object value,List<String> problems){
        if(mode!=null&&!"PERSON_DETECTION".equals(mode)){problems.add("onDetect chỉ dùng cho PERSON_DETECTION.");return;}
        if(!(value instanceof Map<?,?> raw)){problems.add("onDetect phải là object.");return;}
        @SuppressWarnings("unchecked") var o=(Map<String,Object>)raw;
        StepChecks.allowed(o,ON_DETECT_KEYS,problems);
        // Evidence is always captured and uploaded over HTTPS; JPEG never travels over MQTT.
        for(var key:List.of("captureEvidence","upload"))
            if(o.containsKey(key)&&!Boolean.TRUE.equals(o.get(key)))problems.add("onDetect."+key+" chỉ hỗ trợ true.");
        if(o.containsKey("captureMode")&&!"BEST_SHOT".equals(o.get("captureMode")))problems.add("onDetect.captureMode chỉ hỗ trợ BEST_SHOT.");
        StepChecks.integer(o,"durationSeconds",1,MAX_CAPTURE_SECONDS,false,problems);
        StepChecks.integer(o,"maxImages",1,MAX_IMAGES,false,problems);
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> onDetect(StepView step){
        return StepChecks.config(step).get("onDetect") instanceof Map<?,?> o?(Map<String,Object>)o:null;
    }
    private static int setting(Map<String,Object> o,String key,int fallback){return o.get(key) instanceof Number n?n.intValue():fallback;}
    /**
     * onDetect evidence keeps the step RUNNING until Backend face analysis completes it; with analysis disabled it would
     * wait forever. Checked at Mission start (via command) and again at dispatch, before any Media is reserved.
     */
    private void requireAnalysis(StepView step){
        if(!analysisEnabled&&onDetect(step)!=null)throw error(409,"FACE_ANALYSIS_DISABLED",
            "Step '"+step.name()+"': onDetect cần Backend phân tích khuôn mặt nhưng tính năng đang tắt (FACE_ANALYSIS_ENABLED=false).");
    }
    public Command command(Mission mission,StepView step){requireAnalysis(step);return command(step,List.of());}
    /** Reserves one Mission Event and maxImages PENDING Media rows per step (idempotent), bound to this step. */
    public Command prepare(Mission mission,MissionStep missionStep,StepView step){
        var o=onDetect(step);
        if(o==null)return command(step,List.of());
        requireAnalysis(step);
        int images=setting(o,"maxImages",DEFAULT_IMAGES);String key="mission-step:"+missionStep.getMissionStepId()+":evidence";
        var now=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);
        var event=events.findByIdempotencyKey(key).orElseGet(()->events.save(StepChecks.event(missionStep,"PERSON_EVIDENCE_CAPTURED","INFO",
            "Ảnh bằng chứng từ robot","Robot phát hiện người và gửi ảnh để Backend nhận diện khuôn mặt.",key,now)));
        var reserved=new ArrayList<>(media.findByMissionEventMissionEventId(event.getMissionEventId()));
        for(int i=reserved.size();i<images;i++){
            var m=new Media();m.setMissionEvent(event);m.setMediaType("IMAGE");m.setFileName("evidence-"+(i+1)+".jpg");
            m.setMimeType("image/jpeg");m.setUploadStatus("PENDING");m.setUploadAttempt(0);m.setCreatedAt(now);
            // Captured automatically on a detection, not on request: the only media retention may delete.
            m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
            reserved.add(media.save(m));
        }
        return command(step,reserved.stream().map(Media::getMediaId).sorted().limit(images).toList());
    }
    private Command command(StepView step,List<Long> mediaIds){
        var c=StepChecks.config(step);
        // The Step timeout bounds how long the Robot waits for a fresh Vision Worker result (1..30 s).
        int timeout=Math.max(1,Math.min(30,step.timeoutSeconds()==null?10:step.timeoutSeconds()));
        var input=json.createObjectNode().put("mode",(String)c.get("mode")).put("timeout_seconds",timeout);
        if(c.get("minConfidence") instanceof Number n)input.put("min_confidence",n.doubleValue());
        if(c.get("maxAgeSeconds") instanceof Number n)input.put("max_age_seconds",n.intValue());
        var o=onDetect(step);int extra=0;
        if(o!=null){
            int seconds=setting(o,"durationSeconds",DEFAULT_CAPTURE_SECONDS);
            var detect=input.putObject("on_detect").put("capture_mode","BEST_SHOT").put("duration_seconds",seconds)
                .put("max_images",setting(o,"maxImages",DEFAULT_IMAGES));
            var ids=detect.putArray("media_ids");mediaIds.forEach(ids::add);
            extra=seconds+EVIDENCE_UPLOAD_SECONDS;
        }
        return new Command(input.toString(),timeout+2+extra,timeout+17L+extra,false);
    }
}
