package com.hsmibot.media;

import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaUploadService;
import com.hsmibot.media.service.SupabaseMediaStorage;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.house.entity.House;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaUploadServiceTest {
    @Test void uploadsAndPersistsAvailableMetadata() {
        var repository = mock(MediaRepository.class); var storage = mock(SupabaseMediaStorage.class);
        var media = media(); when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(storage.upload(anyString(), eq("image/png"), any())).thenReturn("https://project.supabase.co/storage/v1/object/media/media/robot-7/9/photo.png");
        var service = new MediaUploadService(repository, storage, mock(AlertRepository.class), mock(MissionEventRepository.class), mock(com.hsmibot.house.service.HousePolicyService.class), 1024);
        var result = service.uploadFromGateway(7L, 9L, new MockMultipartFile("file", "photo.png", "image/png", new byte[]{1,2}));
        assertEquals("AVAILABLE", result.uploadStatus()); assertNotNull(result.objectKey()); assertEquals(1, media.getUploadAttempt());
        verify(storage).upload(startsWith("media/house-3/robot-7/event-"), eq("image/png"), any());
    }

    @Test void failedStorageUploadIsPersistedForRetry() {
        var repository = mock(MediaRepository.class); var storage = mock(SupabaseMediaStorage.class);
        var media = media(); when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(storage.upload(anyString(), anyString(), any())).thenThrow(new IllegalStateException("storage unavailable"));
        var service = new MediaUploadService(repository, storage, mock(AlertRepository.class), mock(MissionEventRepository.class), mock(com.hsmibot.house.service.HousePolicyService.class), 1024);
        assertThrows(ApiException.class, () -> service.uploadFromGateway(7L, 9L, new MockMultipartFile("file", "photo.png", "image/png", new byte[]{1})));
        assertEquals("FAILED", media.getUploadStatus()); assertEquals(1, media.getUploadAttempt());
    }

    private Media media() {
        var robot = new Robot(); robot.setRobotId(7L); var house = new House(); house.setHouseId(3L); robot.setHouse(house); var event = new MissionEvent(); event.setMissionEventId(11L); event.setRobot(robot);
        var media = new Media(); media.setMediaId(9L); media.setMissionEvent(event); media.setMediaType("IMAGE"); media.setMimeType("image/png"); media.setFileName("photo.png"); media.setUploadStatus("PENDING"); return media;
    }
}
