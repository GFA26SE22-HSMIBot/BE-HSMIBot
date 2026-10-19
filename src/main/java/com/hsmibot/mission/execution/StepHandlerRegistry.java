package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class StepHandlerRegistry {
    private final Map<String,StepExecutionHandler> handlers;
    public StepHandlerRegistry(List<StepExecutionHandler> installed) {
        var registered=new LinkedHashMap<String,StepExecutionHandler>();
        for(var handler:installed)if(registered.put(handler.type()+"/"+handler.action(),handler)!=null)
            throw new IllegalStateException("Duplicate workflow execution handler");
        handlers=Map.copyOf(registered);
    }
    public boolean supports(String type,String action){return handlers.containsKey(type+"/"+action);}
    public Map<String,Object> params(StepView step){
        var handler=handlers.get(step.stepType()+"/"+step.action());
        if(handler==null)throw error(409,"WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi: "+step.stepType()+"/"+step.action());
        return handler.params(step);
    }
}
