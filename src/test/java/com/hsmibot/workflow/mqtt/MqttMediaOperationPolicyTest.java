package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.entity.MediaStorageOperation;
import com.hsmibot.media.entity.MediaUploadIntent;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MqttMediaOperationPolicyTest {
    @Test void unresolvedOperationsDeferAndConflictRequiresReview() {
        var commands = mock(GatewayCommandRepository.class); var contract = mock(MqttContract.class);
        var intents = mock(MediaUploadIntentRepository.class); var operations = mock(MediaStorageOperationRepository.class);
        var locks = new MediaOperationLock(); var command = new GatewayCommand();
        command.setCommandId(1L); command.setAction("CAPTURE_MEDIA"); command.setPayload("{}");
        var step = new com.hsmibot.mission.entity.MissionStep(); step.setMissionStepId(3L); command.setMissionStep(step);
        when(commands.forMission(10L)).thenReturn(List.of(command));
        when(contract.reservedMedia(command)).thenReturn(List.of(20L));
        when(intents.lockByMediaId(20L)).thenReturn(Optional.empty());
        var coordinator = new MqttMediaCoordinator(commands, contract, mock(MissionExecutionService.class),
                mock(MediaRepository.class), intents, operations, mock(com.hsmibot.mission.repository.MissionEventRepository.class), locks, mock(PlatformTransactionManager.class));
        locks.withLock(20L, () -> {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                for (String status : List.of("RECEIVING", "PREPARED", "DELETE_PREPARED", "DELETE_EFFECT_CONFIRMED")) {
                    var operation = new MediaStorageOperationAccessor(status).value;
                    when(operations.lockByMediaId(20L)).thenReturn(List.of(operation));
                    assertThatThrownBy(() -> coordinator.requireNoUnresolvedOperations(10L))
                            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MQTT_MEDIA_OPERATION_PENDING"));
                }
                when(operations.lockByMediaId(20L)).thenReturn(List.of(new MediaStorageOperationAccessor("CONFLICT").value));
                assertThatThrownBy(() -> coordinator.requireNoUnresolvedOperations(10L))
                        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MQTT_MEDIA_OPERATION_CONFLICT"));
                for (String status : List.of("FINALIZED", "ABORTED")) {
                    when(operations.lockByMediaId(20L)).thenReturn(List.of(new MediaStorageOperationAccessor(status).value));
                    coordinator.requireNoUnresolvedOperations(10L);
                }
                var legacy = new MediaUploadIntent(); legacy.setStatus("PREPARED");
                when(intents.lockByMediaId(20L)).thenReturn(Optional.of(legacy));
                assertThatThrownBy(() -> coordinator.requireNoUnresolvedOperations(10L))
                        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MQTT_MEDIA_OPERATION_PENDING"));
            } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
            return null;
        });
    }
    private static final class MediaStorageOperationAccessor extends MediaStorageOperation {
        final MediaStorageOperation value = this;
        MediaStorageOperationAccessor(String status) { ReflectionTestUtils.setField(this, "status", status); }
    }
}
