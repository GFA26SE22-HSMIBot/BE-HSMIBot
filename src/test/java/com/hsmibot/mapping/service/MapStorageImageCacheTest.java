package com.hsmibot.mapping.service;

import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class MapStorageImageCacheTest {
    @Test
    void readsOnceProtectsCachedBytesAndEvictsDeletedBundle(@TempDir Path root) throws Exception {
        var storage = spy(new MapStorage(root.toRealPath().toString(), 1024));
        byte[] bytes = {1, 2, 3};
        String key = storage.write(Map.of("map.png", bytes, "map.pgm", bytes,
                "map.yaml", bytes, "zones.yaml", bytes, "endpoints.yaml", bytes));

        var first = storage.image(key);
        first.bytes()[0] = 99;
        assertThat(storage.image(key).bytes()).containsExactly(1, 2, 3);
        verify(storage).read(key, "map.png");

        storage.delete(key);
        assertThatThrownBy(() -> storage.image(key)).isInstanceOf(ApiException.class);
    }
}
