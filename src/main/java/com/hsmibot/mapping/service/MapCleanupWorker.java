package com.hsmibot.mapping.service;
import com.hsmibot.mapping.repository.MapRepository;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import java.time.*;
import java.io.IOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;

@Component @EnableScheduling
@ConditionalOnProperty(name="app.mapping.cleanup-enabled",havingValue="true",matchIfMissing=true)
public class MapCleanupWorker {
 private final MapStorage storage;private final MapRepository maps;private final Clock clock;
 @Autowired(required=false) private JdbcTemplate jdbc;
 public MapCleanupWorker(MapStorage storage,MapRepository maps,Clock clock){this.storage=storage;this.maps=maps;this.clock=clock;}
 @Scheduled(fixedDelayString="${app.mapping.cleanup-delay:60000}",initialDelayString="${app.mapping.cleanup-delay:60000}")
 public void run(){
   if(jdbc!=null){
    for(var row:jdbc.query("select cleanup_id,bundle_key,attempts from map_storage_cleanup where status='PENDING' and next_attempt_at<=? order by cleanup_id limit 20",(rs,n)->new Object[]{rs.getLong(1),rs.getString(2),rs.getInt(3)},java.time.LocalDateTime.now(java.time.Clock.systemUTC()))) {
     long id=(Long)row[0];String key=(String)row[1];int attempts=(Integer)row[2];
     try{storage.delete(key);jdbc.update("update map_storage_cleanup set status='COMPLETED',attempts=?,updated_at=? where cleanup_id=?",attempts+1,java.time.LocalDateTime.now(java.time.Clock.systemUTC()),id);}
     catch(IOException e){var next=java.time.LocalDateTime.now(java.time.Clock.systemUTC()).plusMinutes(Math.min(60,1L<<Math.min(attempts,6)));jdbc.update("update map_storage_cleanup set attempts=?,next_attempt_at=?,last_error=?,updated_at=? where cleanup_id=?",attempts+1,next,String.valueOf(e.getMessage()).substring(0,Math.min(500,String.valueOf(e.getMessage()).length())),java.time.LocalDateTime.now(java.time.Clock.systemUTC()),id);}
    }
   }
   try{
     for(var key:storage.oldBundles(clock.instant().minus(Duration.ofDays(1))))
       if(!maps.existsByBundleKey(key))try{storage.delete(key);}catch(IOException ignored){}
   }catch(IOException ignored){}
 }
}
