package com.hsmibot.mission;

import com.hsmibot.media.service.MediaStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class MissionMediaStorageMockTest {
    private MissionPatrolZoneIntegrationTest fixture;
    private MediaStorage storage;

    @BeforeEach void setup() throws Exception {
        fixture = new MissionPatrolZoneIntegrationTest();
        fixture.storage = storage = mock(MediaStorage.class);
        fixture.configureStorage();
    }

    @Test void stagingPublishAndDeleteEvidencePreserveCanonicalBytes() throws Exception {
        byte[] bytes = {1, 2, 3};
        String token = UUID.randomUUID().toString();
        var stage = storage.stage(token, new ByteArrayInputStream(bytes), bytes.length);
        assertThat(stage.size()).isEqualTo(bytes.length);
        assertThat(stage.sha256()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        assertThat(storage.inspectStaging(token)).isEqualTo(stage);
        assertThat(storage.exists("object")).isFalse();
        var published = storage.publish("object", "image/jpeg", stage);
        assertThat(storage.publish("object", "image/jpeg", stage)).isEqualTo(published);
        assertThat(published.size()).isEqualTo(stage.size());
        assertThat(published.sha256()).isEqualTo(stage.sha256());
        assertThat(storage.inspect("object", "image/jpeg")).isEqualTo(published);
        assertThat(storage.inspectForDelete("object", "image/jpeg").object()).isEqualTo(published);
        storage.cleanup(token);
        storage.cleanup(token);
        assertThatThrownBy(() -> storage.inspectStaging(token)).isInstanceOf(NoSuchFileException.class);
        assertThat(storage.open("object").readAllBytes()).containsExactly(bytes);
    }

    @Test void publishRequiresValidStageAndNeverOverwritesDifferentObject() throws Exception {
        var first = storage.stage(UUID.randomUUID().toString(), new ByteArrayInputStream(new byte[]{1}), 1);
        var second = storage.stage(UUID.randomUUID().toString(), new ByteArrayInputStream(new byte[]{2}), 1);
        var original = storage.publish("object", "image/jpeg", first);
        assertThatThrownBy(() -> storage.publish("object", "image/jpeg", second)).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(storage.inspect("object", "image/jpeg")).isEqualTo(original);
        assertThat(storage.open("object").readAllBytes()).containsExactly(1);
        storage.cleanup(second.token());
        assertThatThrownBy(() -> storage.publish("another", "image/jpeg", second)).isInstanceOf(NoSuchFileException.class);
        assertThat(storage.exists("another")).isFalse();
    }

    @Test void corruptedStagingCannotBecomeCanonicalAndCleanupCanRepeat() throws Exception {
        String token = UUID.randomUUID().toString();
        var staged = storage.stage(token, new ByteArrayInputStream(new byte[]{1, 2}), 2);
        fixture.stagedObjects.put(token, new byte[]{1, 3});
        assertThatThrownBy(() -> storage.publish("object", "image/jpeg", staged))
                .isInstanceOf(java.io.IOException.class);
        assertThat(storage.exists("object")).isFalse();
        storage.cleanup(token);
        storage.cleanup(token);
        assertThatThrownBy(() -> storage.inspectStaging(token)).isInstanceOf(NoSuchFileException.class);
    }
}
