package com.hsmibot.mission;

import com.hsmibot.media.entity.Media;
import com.hsmibot.mission.entity.MissionEvent;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Test-only experiment, not a retry/idempotency or production adapter. */
final class PreallocatedMediaJdbcPrototype {
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    PreallocatedMediaJdbcPrototype(JdbcTemplate jdbc,EntityManager entityManager){this.jdbc=jdbc;this.entityManager=entityManager;}

    Media insert(long id,MissionEvent event){
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Transaction required");
        if(event==null || !entityManager.contains(event) || event.getMissionEventId()==null)throw new IllegalArgumentException("Managed MissionEvent required");
        entityManager.flush();
        jdbc.update("insert into media(media_id,mission_event_id,media_type,file_name,mime_type,upload_status,upload_attempt,media_source,created_at) values (?,?, 'IMAGE','adapter-proof.jpg','image/jpeg','PENDING',0,'ROBOT_EVENT',now())",id,event.getMissionEventId());
        Media result=entityManager.find(Media.class,id);
        if(result==null)throw new IllegalStateException("Inserted Media is not visible in persistence context");
        return result;
    }
}
