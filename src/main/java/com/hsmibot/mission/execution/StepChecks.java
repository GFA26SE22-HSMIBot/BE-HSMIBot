package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** Shared static-config checks; messages are Vietnamese and name the offending field. */
final class StepChecks {
    static final Set<String> SEVERITIES=Set.of("INFO","LOW","MEDIUM","HIGH","WARNING","CRITICAL");
    private static final Pattern CODE=Pattern.compile("[A-Z][A-Z0-9_]{0,79}");
    private StepChecks(){}

    static Map<String,Object> config(StepView s){return s.staticConfig()==null?Map.of():s.staticConfig();}
    /** Runtime has no variable mapping; retryCount is never acted on (no automatic retry). */
    static List<String> common(StepView s){
        var problems=new ArrayList<String>();
        if((s.inputContract()!=null&&!s.inputContract().isEmpty())||(s.outputMapping()!=null&&!s.outputMapping().isEmpty()))
            problems.add("Input/output mapping chưa được hỗ trợ khi thực thi.");
        Object version=config(s).get("schemaVersion");
        if(version!=null&&!(version instanceof Number n&&n.intValue()==1&&n.doubleValue()==1))problems.add("schemaVersion phải bằng 1.");
        return problems;
    }
    static void allowed(Map<String,Object> c,Set<String> keys,List<String> problems){
        for(var k:c.keySet())if(!keys.contains(k))problems.add("Field "+k+" không được hỗ trợ.");
    }
    static String text(Map<String,Object> c,String key,int max,boolean required,List<String> problems){
        Object v=c.get(key);
        if(v==null){if(required)problems.add(key+" là bắt buộc.");return null;}
        if(!(v instanceof String s)||s.isBlank()||s.length()>max){problems.add(key+" phải là chuỗi 1.."+max+" ký tự.");return null;}
        return s;
    }
    /** JSON integer within bounds; booleans and fractions are rejected. */
    static Integer integer(Map<String,Object> c,String key,int min,int max,boolean required,List<String> problems){
        Object v=c.get(key);
        if(v==null){if(required)problems.add(key+" là bắt buộc.");return null;}
        if(!(v instanceof Integer||v instanceof Long||v instanceof Short||v instanceof java.math.BigInteger)
                ||((Number)v).longValue()<min||((Number)v).longValue()>max){problems.add(key+" phải là số nguyên "+min+".."+max+".");return null;}
        return ((Number)v).intValue();
    }
    static void code(Map<String,Object> c,String key,List<String> problems){
        var v=text(c,key,80,true,problems);
        if(v!=null&&!CODE.matcher(v).matches())problems.add(key+" chỉ gồm chữ hoa, số và dấu gạch dưới.");
    }
    static void severity(Map<String,Object> c,List<String> problems){
        var v=text(c,"severity",16,true,problems);
        if(v!=null&&!SEVERITIES.contains(v))problems.add("severity phải là một trong "+new TreeSet<>(SEVERITIES)+".");
    }
    static MissionEvent event(MissionStep s,String type,String severity,String title,String description,String key,LocalDateTime now){
        var m=s.getMissionTask().getMission();var e=new MissionEvent();
        e.setMission(m);e.setMissionStep(s);e.setRobot(m.getRobot());e.setEventType(type);e.setSeverity(severity);
        e.setSource("MISSION");e.setTitle(title==null?type:title);e.setDescription(description);e.setOccurredAt(now);e.setIdempotencyKey(key);
        return e;
    }
}
