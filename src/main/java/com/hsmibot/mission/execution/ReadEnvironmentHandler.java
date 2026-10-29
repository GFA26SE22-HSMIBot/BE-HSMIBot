package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttContract;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;

/** Robot samples the Arduino environment sensors; outputs are raw ADC/DHT22 values, not calibrated units. */
@Component @RequiredArgsConstructor
public class ReadEnvironmentHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","sensors","durationSeconds","sampleIntervalMs");
    private final JsonMapper json;
    public String type(){return "SENSE_AND_DETECT";}
    public String action(){return "READ_ENVIRONMENT";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        if(!(c.get("sensors") instanceof List<?> sensors)||sensors.isEmpty()||sensors.size()>4
                ||!sensors.stream().allMatch(s->s instanceof String v&&MqttContract.SENSORS.contains(v))||new HashSet<>(sensors).size()!=sensors.size())
            problems.add("sensors phải là danh sách không trùng gồm SMOKE, TEMPERATURE, HUMIDITY, AIR_QUALITY.");
        StepChecks.integer(c,"durationSeconds",1,60,false,problems);
        StepChecks.integer(c,"sampleIntervalMs",100,10000,false,problems);
        return problems;
    }
    public Command command(Mission mission,StepView step){
        var c=StepChecks.config(step);var input=json.createObjectNode();
        var sensors=input.putArray("sensors");((List<?>)c.get("sensors")).forEach(s->sensors.add((String)s));
        int duration=c.get("durationSeconds") instanceof Number n?n.intValue():0;
        if(duration>0)input.put("duration_seconds",duration);
        input.put("sample_interval_ms",c.get("sampleIntervalMs") instanceof Number n?n.intValue():500);
        // The Robot allows duration + 5 s to sample; expiry adds transit margin on top.
        return new Command(input.toString(),duration+5,duration+20L,false);
    }
}
