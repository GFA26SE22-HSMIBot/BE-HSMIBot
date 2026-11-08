package com.hsmibot.media;

import com.hsmibot.media.api.MediaUploadStatusRequest;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.media.service.MediaService;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaUploadStatusTransitionTest {
    private static final long MEDIA_ID = 17L;
    private static final long EVENT_ID = 23L;
    private static final long ACCOUNT_ID = 31L;
    private static final Set<String> STATUSES = Set.of("PENDING", "UPLOADING", "AVAILABLE", "FAILED", "MISSING", "DELETED");
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "PENDING", Set.of("PENDING"),
            "UPLOADING", Set.of("PENDING", "UPLOADING", "FAILED"),
            "FAILED", Set.of("PENDING", "FAILED"));

    @Test
    void coversEveryCurrentAndRequestedStatusPair() {
        for (String current : STATUSES) {
            for (String next : STATUSES) {
                var media = media(current);
                var repository = mock(MediaRepository.class);
                when(repository.lockById(MEDIA_ID)).thenReturn(Optional.of(media));
                when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
                var events = mock(MissionEventRepository.class);
                when(events.existsAccessible(EVENT_ID, ACCOUNT_ID)).thenReturn(true);
                var service = service(repository, events);

                if (ALLOWED.getOrDefault(current, Set.of()).contains(next)) {
                    var result = service.uploadStatus(ACCOUNT_ID, MEDIA_ID, new MediaUploadStatusRequest(next, null));
                    assertEquals(next, result.uploadStatus(), current + " -> " + next);
                    assertEquals(next, media.getUploadStatus(), current + " -> " + next);
                    verify(repository).save(media);
                } else {
                    assertThrows(IllegalArgumentException.class,
                            () -> service.uploadStatus(ACCOUNT_ID, MEDIA_ID, new MediaUploadStatusRequest(next, null)),
                            current + " -> " + next);
                    verify(repository, never()).save(any());
                }
            }
        }
    }

    @Test
    void nullCurrentStatusUsesPendingTransitionRules() {
        for (String next : STATUSES) {
            var media = media(null);
            var repository = mock(MediaRepository.class);
            when(repository.lockById(MEDIA_ID)).thenReturn(Optional.of(media));
            when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
            var events = mock(MissionEventRepository.class);
            when(events.existsAccessible(EVENT_ID, ACCOUNT_ID)).thenReturn(true);

            if (ALLOWED.get("PENDING").contains(next)) {
                assertEquals(next, service(repository, events)
                        .uploadStatus(ACCOUNT_ID, MEDIA_ID, new MediaUploadStatusRequest(next, null)).uploadStatus());
                assertEquals(next, media.getUploadStatus());
                verify(repository).save(media);
            } else {
                assertThrows(IllegalArgumentException.class,
                        () -> service(repository, events).uploadStatus(ACCOUNT_ID, MEDIA_ID, new MediaUploadStatusRequest(next, null)),
                        "null -> " + next);
                verify(repository, never()).save(any());
            }
        }
    }

    private static MediaService service(MediaRepository media, MissionEventRepository events) {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new MediaService(media, mock(com.hsmibot.alert.repository.AlertRepository.class), events,
                mock(com.hsmibot.house.service.HouseAccess.class),
                mock(com.hsmibot.house.service.HousePolicyService.class), mock(MediaStorage.class),
                new MediaOperationLock(), manager, mock(com.hsmibot.media.repository.MediaUploadIntentRepository.class),
                mock(com.hsmibot.media.repository.MediaStorageOperationRepository.class),
                mock(com.hsmibot.media.repository.MediaStorageOperationTransitions.class),
                mock(org.springframework.jdbc.core.JdbcTemplate.class));
    }

    private static Media media(String status) {
        var event = new MissionEvent();
        event.setMissionEventId(EVENT_ID);
        var media = new Media();
        media.setMediaId(MEDIA_ID);
        media.setMissionEvent(event);
        media.setUploadStatus(status);
        return media;
    }
}
