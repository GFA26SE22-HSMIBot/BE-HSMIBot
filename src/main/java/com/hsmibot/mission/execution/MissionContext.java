package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;

/** Outputs of completed steps in execution order, rebuilt from persisted rows; never an authority for dispatch safety. */
public record MissionContext(List<Entry> entries) {
    public record Entry(StepView step, Long missionStepId, JsonNode output) {}

    public static MissionContext restore(List<MissionStep> steps,JsonMapper json) {
        var entries=new ArrayList<Entry>();
        for(var s:steps)if("COMPLETED".equals(s.getStatus())&&s.getOutputData()!=null)
            entries.add(new Entry(json.readValue(s.getInputData(),StepView.class),s.getMissionStepId(),json.readTree(s.getOutputData())));
        return new MissionContext(List.copyOf(entries));
    }

    /** {@code steps.<definitionStepId>.output.<path>}, or a dotted path searched from the latest completed step backwards. */
    public Optional<JsonNode> resolve(String reference) {
        var parts=reference.split("\\.",-1);
        if(reference.startsWith("steps.")){
            if(parts.length<4||!"output".equals(parts[2]))return Optional.empty();
            for(var e:entries)if(parts[1].equals(String.valueOf(e.step().stepId())))return walk(e.output(),Arrays.copyOfRange(parts,3,parts.length));
            return Optional.empty();
        }
        for(int i=entries.size()-1;i>=0;i--){
            var output=entries.get(i).output();
            if(output.isObject()&&output.has(parts[0]))return walk(output,parts);
        }
        return Optional.empty();
    }
    private static Optional<JsonNode> walk(JsonNode node,String[] path) {
        for(var key:path){
            if(key.isEmpty()||!node.isObject()||!node.has(key))return Optional.empty();
            node=node.get(key);
        }
        return Optional.of(node);
    }
}
