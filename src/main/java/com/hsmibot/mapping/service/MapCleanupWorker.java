package com.hsmibot.mapping.service;
import com.hsmibot.mapping.repository.MapRepository;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import java.time.*;
import java.io.IOException;

@Component @EnableScheduling
@ConditionalOnProperty(name="app.mapping.cleanup-enabled",havingValue="true",matchIfMissing=true)
public class MapCleanupWorker {
 private final MapStorage storage;private final MapRepository maps;private final Clock clock;
 public MapCleanupWorker(MapStorage storage,MapRepository maps,Clock clock){this.storage=storage;this.maps=maps;this.clock=clock;}
 @Scheduled(fixedDelayString="${app.mapping.cleanup-delay:60000}",initialDelayString="${app.mapping.cleanup-delay:60000}")
 public void run(){
   try{
     for(var key:storage.oldBundles(clock.instant().minus(Duration.ofDays(1))))
       if(!maps.existsByBundleKey(key))try{storage.delete(key);}catch(IOException ignored){}
   }catch(IOException ignored){}
 }
}
