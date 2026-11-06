package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigInteger;
import java.util.*;

/**
 * MQTT v2 WAIT: the Robot waits exactly one second; FE/seed configs write durationSeconds.
 * Command validity is retrySeconds plus scan, execution and result slack. The step's timeoutSeconds is not that budget.
 */
@Component @RequiredArgsConstructor
public class WaitHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","duration_seconds","durationSeconds");
    /** Outbox can miss the dispatch instant by one scan, then miss the retry instant by another. */
    static final int SCAN_SLACK_SECONDS=2;
    /** Robot contract: this action always waits one second. */
    static final int ROBOT_WAIT_SECONDS=1;
    /** Slack for the STEP_RESULT to arrive and be accepted after the robot finishes. */
    static final int RESULT_SLACK_SECONDS=2;
    private final JsonMapper json;
    private final MqttSettings mqtt;
    public String type(){return "CONDITION";}
    public String action(){return "WAIT";}
    /** Validity added into the batch expiry sum. Later commands keep the existing cumulative offset. */
    long validitySeconds(){return (long)mqtt.getRetrySeconds()+SCAN_SLACK_SECONDS+ROBOT_WAIT_SECONDS+RESULT_SLACK_SECONDS;}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        boolean snake=c.containsKey("duration_seconds"),camel=c.containsKey("durationSeconds");
        Object d=snake?c.get("duration_seconds"):c.get("durationSeconds");
        boolean integral=d instanceof Integer||d instanceof Long||d instanceof Short||d instanceof BigInteger;
        if(snake==camel||!integral||((Number)d).longValue()!=1)problems.add("WAIT yêu cầu duration_seconds integer 1.");
        if(step.retryCount()!=null&&step.retryCount()!=0)problems.add("Chưa hỗ trợ tự retry WAIT.");
        if(step.timeoutSeconds()!=null&&(step.timeoutSeconds()<1||step.timeoutSeconds()>86400))problems.add("timeoutSeconds phải trong khoảng 1..86400.");
        return problems;
    }
    public Command command(Mission mission,StepView step){
        return new Command(json.writeValueAsString(step),ROBOT_WAIT_SECONDS,validitySeconds(),false);
    }
}
