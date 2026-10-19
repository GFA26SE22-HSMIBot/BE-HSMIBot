package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionStep;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;
import java.util.*;

/** Request-local RAM context reconstructed from committed snapshots/results, never an authority for dispatch safety. */
public record WorkflowContext(
    @io.swagger.v3.oas.annotations.media.Schema(description="Biến workflow RAM; v1 chỉ chấp nhận tập rỗng") Map<String,Object> variables,
    @io.swagger.v3.oas.annotations.media.Schema(description="Output bền vững theo execution step ID; dựng lại mỗi lần dùng") Map<String,Map<String,Object>> stepOutputs) {
    public static WorkflowContext restore(List<MissionStep> steps,JsonMapper json) {
        var outputs=new LinkedHashMap<String,Map<String,Object>>();
        for(var step:steps)if(step.getOutputData()!=null)outputs.put("step-"+step.getMissionStepId(),json.readValue(step.getOutputData(),new TypeReference<Map<String,Object>>(){}));
        // Global/input/output mappings are explicitly rejected by the first-phase executable validator.
        return new WorkflowContext(Map.of(),Collections.unmodifiableMap(outputs));
    }
}
