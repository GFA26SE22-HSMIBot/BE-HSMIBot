package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-process RESULT_ACK memory so a Robot STEP_RESULT replay storm does not re-enter RDS
 * on the single mqtt-inbound thread. Empty after process restart; the durable receipt path still works.
 */
@Component
public class MqttResultAckCache {
    static final int CAPACITY = 2048;

    private record Entry(String payloadHash, String resultAck) {}

    private final Map<Long, Entry> byCommand = Collections.synchronizedMap(new LinkedHashMap<>(CAPACITY + 16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Entry> eldest) {
            return size() > CAPACITY;
        }
    });

    /** @return cached RESULT_ACK JSON, or null on miss */
    public String lookup(long commandId, String payloadHash) {
        Entry entry;
        synchronized (byCommand) {
            entry = byCommand.get(commandId);
        }
        if (entry == null) return null;
        if (!entry.payloadHash().equals(payloadHash)) {
            throw new ApiException(HttpStatus.CONFLICT, "MQTT_RESULT_CONFLICT",
                    "MQTT command/result không khớp trạng thái hoặc định danh Mission.");
        }
        return entry.resultAck();
    }

    public void remember(long commandId, String payloadHash, String resultAck) {
        if (resultAck == null || payloadHash == null) return;
        byCommand.put(commandId, new Entry(payloadHash, resultAck));
    }

    public boolean remembered(long commandId) {
        return byCommand.containsKey(commandId);
    }

    int sizeForTest() {
        return byCommand.size();
    }
}
