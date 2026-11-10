package com.hsmibot.mapping.studio;

import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static com.hsmibot.house.service.HouseAccess.error;

/** Latest live preview and the last saved bundles per Robot, in memory only; a Backend restart loses them. */
@Component
public class MappingPreviewStore {
    public static final int SAVED_PER_ROBOT = 3;
    public record Meta(long sequence, double resolution, double originX, double originY, int width, int height, Instant receivedAt) {}
    public record Preview(Meta meta, byte[] png) {}
    public record Saved(String name, Meta meta, byte[] pgm, String yaml) {}
    private final Map<Long, Preview> previews = new ConcurrentHashMap<>();
    private final Map<Long, Deque<Saved>> saved = new ConcurrentHashMap<>();

    /** Only a strictly newer sequence replaces the stored preview. */
    public void preview(Long robotId, Meta meta, byte[] png) {
        previews.compute(robotId, (id, old) -> {
            if (old != null && meta.sequence() <= old.meta().sequence()) throw stale();
            return new Preview(meta, png);
        });
    }
    public Optional<Preview> preview(Long robotId) { return Optional.ofNullable(previews.get(robotId)); }

    /**
     * Re-uploading the identical bundle for a name is idempotent (a Gateway retry after a lost response);
     * an older or equal sequence with different content is stale. The oldest bundle beyond three is dropped.
     */
    public void saved(Long robotId, Saved bundle) {
        synchronized (saved) {
            var list = saved.computeIfAbsent(robotId, id -> new ArrayDeque<>());
            var old = list.stream().filter(s -> s.name().equals(bundle.name())).findFirst().orElse(null);
            if (old != null && bundle.meta().sequence() <= old.meta().sequence()) {
                if (bundle.meta().sequence() == old.meta().sequence() && Arrays.equals(old.pgm(), bundle.pgm())) return;
                throw stale();
            }
            if (old != null) list.remove(old);
            list.addFirst(bundle);
            while (list.size() > SAVED_PER_ROBOT) list.removeLast();
        }
    }
    /** Most recent first. */
    public List<Saved> saved(Long robotId) {
        synchronized (saved) { return List.copyOf(saved.getOrDefault(robotId, new ArrayDeque<>())); }
    }
    public Optional<Saved> saved(Long robotId, String name) {
        return saved(robotId).stream().filter(s -> s.name().equals(name)).findFirst();
    }
    private static com.hsmibot.common.api.ApiException stale() {
        return error(409, "MAPPING_PREVIEW_STALE", "sequence không mới hơn bản đã lưu.");
    }
}
