package com.hsmibot.configsync.service;

import com.hsmibot.workflow.mqtt.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.Map;

/** Retries only persisted Sync Now requests; never scans/synchronizes arbitrary newer data. */
@Component @RequiredArgsConstructor
@ConditionalOnProperty(name="app.robot.mqtt.enabled",havingValue="true")
public class ConfigurationSyncNotifier {
    private final ConfigurationSyncService service;
    private final ConfigurationDocuments documents;
    private final MqttWire wire;
    private final MqttSettings settings;

    @Scheduled(fixedDelayString="${app.robot.config-sync.notification-delay-ms:3000}")
    public void notifyPending() {
        if(!wire.ready())return;
        for(var r:service.notifications()) {
            try {
                String payload=documents.encode(Map.of("schemaVersion",1,"type","CONFIG_SYNC_REQUEST","robotId",r.robotId(),
                    "requestId",r.requestId(),"configVersion",r.configVersion(),"snapshotSha256",r.snapshotSha256()));
                wire.publish(settings.configurationSyncRequests(),payload,30);
            } catch(RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Configuration sync notification deferred ({})",e.getClass().getSimpleName());
            }
        }
    }
}
