package com.hsmibot.security;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Clock;
import java.util.UUID;
@Service
public class SecurityAudit {
    private final SecurityAuditRepository events; private final Clock clock;
    public SecurityAudit(SecurityAuditRepository events,Clock clock){this.events=events;this.clock=clock;}
    @Transactional(propagation=Propagation.MANDATORY)
    public void record(Long actor,String action,String type,Object id,String reason){
        var e=new SecurityAuditEvent();e.setEventId(UUID.randomUUID());e.setActorAccountId(actor);e.setAction(action);
        e.setTargetType(type);e.setTargetId(String.valueOf(id));e.setOutcome("SUCCESS");e.setReason(reason);e.setOccurredAt(clock.instant());
        var request=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if(request instanceof org.springframework.web.context.request.ServletRequestAttributes attrs){
            Object existing=attrs.getRequest().getAttribute("securityAuditCorrelationId");
            String correlation=existing instanceof String value?value:UUID.randomUUID().toString();
            attrs.getRequest().setAttribute("securityAuditCorrelationId",correlation);e.setCorrelationId(correlation);
        }
        events.save(e);
    }
}
