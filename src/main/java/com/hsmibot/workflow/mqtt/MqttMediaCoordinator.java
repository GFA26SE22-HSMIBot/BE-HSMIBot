package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.entity.MediaStorageOperation;
import com.hsmibot.media.entity.MediaUploadIntent;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.UUID;
import java.util.Set;

/** Discovers all existing mission Media before obtaining mutexes and opening a write transaction. */
@Component
public class MqttMediaCoordinator {
    private record CommandSnapshot(long id, long stepId, String action, String payload, List<Long> mediaIds) {}
    private record OperationSnapshot(UUID id, long generation, UUID token, String type, String status, String accounting) {}
    private record IntentSnapshot(String token, String key, String status, Long size, String checksum) {}
    private record MediaSnapshot(long id, boolean exists, String status, String key, String hash, Long size,
                                 boolean pinned, Long eventId, Long missionId, Long stepId,
                                 IntentSnapshot intent, List<OperationSnapshot> operations) {}
    private record Snapshot(long missionId, List<CommandSnapshot> commands, List<Long> mediaIds, List<MediaSnapshot> media) {}
    private static final class Changed extends RuntimeException {}

    private final GatewayCommandRepository commands;
    private final MqttContract contract;
    private final MissionExecutionService execution;
    private final MediaRepository media;
    private final MediaUploadIntentRepository intents;
    private final MediaStorageOperationRepository operations;
    private final com.hsmibot.mission.repository.MissionEventRepository events;
    private final MediaOperationLock mutexes;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public MqttMediaCoordinator(GatewayCommandRepository commands, MqttContract contract,
            MissionExecutionService execution, MediaRepository media, MediaUploadIntentRepository intents,
            MediaStorageOperationRepository operations, com.hsmibot.mission.repository.MissionEventRepository events, MediaOperationLock mutexes,
            PlatformTransactionManager manager) {
        this.commands = commands; this.contract = contract; this.execution = execution;
        this.media = media; this.intents = intents; this.operations = operations; this.events = events; this.mutexes = mutexes;
        this.read = new TransactionTemplate(manager); this.read.setReadOnly(true);
        this.write = new TransactionTemplate(manager);
    }

    public <T> T forMission(long missionId, Supplier<T> action) {
        return coordinate(() -> snapshot(missionId, List.of()), action);
    }

    public <T> T forMissionWithMedia(long missionId, List<Long> extraIds, Supplier<T> action) {
        var ids = extraIds.stream().distinct().sorted().toList();
        return coordinate(() -> snapshot(missionId, ids), action);
    }

    public <T> T forCommand(long commandId, Supplier<T> action) {
        return coordinate(() -> snapshot(commands.missionId(commandId).orElseThrow(MqttContract::invalid), List.of()), action);
    }

    /** Called under the already-held complete mutex set and write transaction, before a workflow Media mutation. */
    public void requireNoUnresolvedOperations(long missionId) {
        requireNoUnresolvedOperations(missionId, List.of());
    }

    public void requireNoUnresolvedOperations(long missionId, List<Long> extraIds) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Media operation validation requires a transaction");
        var ids = java.util.stream.Stream.concat(commandSnapshot(missionId).stream().flatMap(c -> c.mediaIds().stream()), extraIds.stream()).distinct().sorted().toList();
        if (ids.stream().anyMatch(id -> !mutexes.heldByCurrentThread(id)))
            throw new IllegalStateException("Complete Media mutex set required");
        for (long id : ids) {
            var old = intents.lockByMediaId(id).orElse(null);
            if (old != null && !"FINALIZED".equals(old.getStatus())) {
                if (Set.of("RECEIVING", "PREPARED").contains(old.getStatus())) throw operationPending();
                throw operationConflict();
            }
        }
        for (long id : ids) for (var operation : operations.lockByMediaId(id)) {
            if ("CONFLICT".equals(operation.getStatus())) throw operationConflict();
            if (Set.of("RECEIVING", "PREPARED", "DELETE_PREPARED", "DELETE_EFFECT_CONFIRMED").contains(operation.getStatus()))
                throw operationPending();
            if (!Set.of("FINALIZED", "ABORTED").contains(operation.getStatus())) throw operationConflict();
        }
    }

    private static ApiException operationPending() {
        return new ApiException(HttpStatus.CONFLICT, "MQTT_MEDIA_OPERATION_PENDING", "Media đang được xử lý; vui lòng thử lại.");
    }
    private static ApiException operationConflict() {
        return new ApiException(HttpStatus.CONFLICT, "MQTT_MEDIA_OPERATION_CONFLICT", "Media cần đối soát trước khi xử lý.");
    }

    private <T> T coordinate(Supplier<Snapshot> discovery, Supplier<T> action) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("MQTT Media mutexes require a non-transactional caller");
        for (int attempt = 0; attempt < 3; attempt++) {
            Snapshot expected = Objects.requireNonNull(read.execute(s -> discovery.get()));
            try {
                return mutexes.withLocks(expected.mediaIds(), () -> write.execute(s -> {
                    execution.lock(expected.missionId());
                    var commandsNow = commandSnapshot(expected.missionId());
                    if (!expected.commands().equals(commandsNow)) throw new Changed();
                    // Lock every Media row before locking any intent or V58 operation row.
                    var lockedMedia = expected.mediaIds().stream().map(id -> media.lockById(id).orElse(null)).toList();
                    lockedMedia.stream().filter(Objects::nonNull).map(Media::getMissionEvent).filter(Objects::nonNull)
                            .map(e -> e.getMissionEventId()).distinct().sorted().forEach(id -> events.lockById(id).orElseThrow(Changed::new));
                    var lockedIntents = expected.mediaIds().stream().map(id -> intents.lockByMediaId(id).orElse(null)).toList();
                    var lockedOperations = expected.mediaIds().stream().map(operations::lockByMediaId).toList();
                    var actual = new java.util.ArrayList<MediaSnapshot>();
                    for (int i = 0; i < expected.mediaIds().size(); i++) {
                        long id = expected.mediaIds().get(i);
                        actual.add(mediaSnapshot(id, lockedMedia.get(i), lockedIntents.get(i), lockedOperations.get(i)));
                    }
                    if (!expected.media().equals(actual)) throw new Changed();
                    validateOwnership(expected.missionId(), expected.commands(), expected.mediaIds(), lockedMedia);
                    return action.get();
                }));
            } catch (Changed changed) {
                // The transaction has rolled back and withLocks has released every mutex here.
            }
        }
        throw new ApiException(HttpStatus.CONFLICT, "MQTT_MEDIA_SNAPSHOT_CHANGED", "Mission đã thay đổi; vui lòng thử lại.");
    }

    private Snapshot snapshot(long missionId, List<Long> extraIds) {
        var items = commandSnapshot(missionId);
        var ids = java.util.stream.Stream.concat(items.stream().flatMap(item -> item.mediaIds().stream()), extraIds.stream()).distinct().sorted().toList();
        var snapshots = ids.stream().map(id -> mediaSnapshot(id, media.findById(id).orElse(null),
                intents.findById(id).orElse(null), operations.findByMediaIdOrderByGenerationAsc(id))).toList();
        return new Snapshot(missionId, items, ids, snapshots);
    }

    private List<CommandSnapshot> commandSnapshot(long missionId) {
        return commands.forMission(missionId).stream()
                .map(c -> new CommandSnapshot(c.getCommandId(), c.getMissionStep().getMissionStepId(), c.getAction(), c.getPayload(),
                        contract.reservedMedia(c).stream().distinct().sorted().toList()))
                .toList();
    }

    /** Existing command-owned Media may only be mutated by the MissionStep that reserved it. */
    private static void validateOwnership(long missionId, List<CommandSnapshot> commands, List<Long> ids, List<Media> rows) {
        var byId = new java.util.HashMap<Long, Media>();
        for (int i = 0; i < ids.size(); i++) if (rows.get(i) != null) byId.put(ids.get(i), rows.get(i));
        for (var command : commands) for (long id : command.mediaIds()) {
            Media row = byId.get(id);
            // Historical ACK replay may refer to an already physically deleted metadata row.
            if (row == null) continue;
            var event = row.getMissionEvent();
            if (event == null || event.getMission() == null || !Objects.equals(event.getMission().getMissionId(), missionId) || event.getMissionStep() == null ||
                    !Objects.equals(event.getMissionStep().getMissionStepId(), command.stepId()))
                throw new ApiException(HttpStatus.CONFLICT, "MQTT_MEDIA_OWNERSHIP_MISMATCH", "Media không thuộc MissionStep này.");
        }
    }

    private static MediaSnapshot mediaSnapshot(long id, Media m, MediaUploadIntent intent, List<MediaStorageOperation> ledger) {
        var old = intent == null ? null : new IntentSnapshot(intent.getStagingToken(), intent.getObjectKey(),
                intent.getStatus(), intent.getSizeBytes(), intent.getSha256());
        var entries = ledger.stream().map(o -> new OperationSnapshot(o.getOperationId(), o.getGeneration(),
                o.getAttemptToken(), o.getOperationType(), o.getStatus(), o.getAccountingStatus())).toList();
        var event = m == null ? null : m.getMissionEvent();
        return new MediaSnapshot(id, m != null, m == null ? null : m.getUploadStatus(), m == null ? null : m.getObjectKey(),
                m == null ? null : m.getStorageSha256(), m == null ? null : m.getStorageSizeBytes(),
                m != null && m.isPinned(), event == null ? null : event.getMissionEventId(),
                event == null || event.getMission() == null ? null : event.getMission().getMissionId(),
                event == null || event.getMissionStep() == null ? null : event.getMissionStep().getMissionStepId(), old, entries);
    }
}
