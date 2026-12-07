package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MqttResultAckCacheTest {
    final MqttResultAckCache cache = new MqttResultAckCache();

    @Test void missReturnsNull() {
        assertThat(cache.lookup(1L, "abc")).isNull();
    }

    @Test void matchingHashReturnsAck() {
        cache.remember(9L, "hash-a", "{\"type\":\"RESULT_ACK\"}");
        assertThat(cache.lookup(9L, "hash-a")).isEqualTo("{\"type\":\"RESULT_ACK\"}");
        assertThat(cache.remembered(9L)).isTrue();
    }

    @Test void conflictingHashIsRejected() {
        cache.remember(9L, "hash-a", "ack");
        assertThatThrownBy(() -> cache.lookup(9L, "hash-b")).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("MQTT_RESULT_CONFLICT");
    }

    @Test void capacityEvictsOldestAccessOrder() {
        for (long i = 0; i < MqttResultAckCache.CAPACITY + 25; i++) {
            cache.remember(i, "h" + i, "ack" + i);
        }
        assertThat(cache.sizeForTest()).isLessThanOrEqualTo(MqttResultAckCache.CAPACITY);
        assertThat(cache.lookup(0L, "h0")).isNull();
        assertThat(cache.lookup(MqttResultAckCache.CAPACITY + 24L, "h" + (MqttResultAckCache.CAPACITY + 24)))
                .isEqualTo("ack" + (MqttResultAckCache.CAPACITY + 24));
    }
}
