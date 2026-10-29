package com.hsmibot.mission.execution;

import org.springframework.stereotype.Component;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class StepHandlerRegistry {
    private final Map<String,StepExecutionHandler> handlers;
    public StepHandlerRegistry(List<StepExecutionHandler> installed) {
        var registered=new LinkedHashMap<String,StepExecutionHandler>();
        for(var handler:installed)if(registered.put(key(handler.type(),handler.action()),handler)!=null)
            throw new IllegalStateException("Duplicate workflow execution handler");
        handlers=Collections.unmodifiableMap(registered);
    }
    public Optional<StepExecutionHandler> find(String type,String action){return Optional.ofNullable(handlers.get(key(type,action)));}
    public StepExecutionHandler require(String type,String action){
        return find(type,action).orElseThrow(()->error(409,"WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi: "+type+"/"+action));
    }
    public boolean executable(String type,String action){return handlers.containsKey(key(type,action));}
    public Collection<StepExecutionHandler> all(){return handlers.values();}
    private static String key(String type,String action){return type+"/"+action;}
}
