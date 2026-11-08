package com.hsmibot.media;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaUploadService;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.house.entity.House;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaUploadServiceTest {
    @Test void retryAfterPublishedObjectAndRolledBackMetadataRequiresSameBytes(@TempDir Path temp) throws Exception {
        var storage = new com.hsmibot.media.service.LocalMediaStorage(temp.resolve("media").toString(), "", 1024, 4096, 0, false, 3, "LOCAL_VPS");
        String key = "media/house-3/robot-7/event-11/media-9/photo.png";
        storage.store(key, "image/png", new ByteArrayInputStream(new byte[]{1,2}), 2);
        var repository = mock(MediaRepository.class); var row = media();
        when(repository.lockById(9L)).thenReturn(Optional.of(row)); when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        var conflict = assertThrows(ApiException.class, () -> service(repository, storage).uploadFromGateway(7L, 9L,
                new MockMultipartFile("file", "photo.png", "image/png", new byte[]{2,1})));
        assertEquals(org.springframework.http.HttpStatus.CONFLICT, conflict.status());
        assertArrayEquals(new byte[]{1,2}, storage.open(key).readAllBytes());
        assertEquals("AVAILABLE", service(repository, storage).uploadFromGateway(7L, 9L,
                new MockMultipartFile("file", "photo.png", "image/png", new byte[]{1,2})).uploadStatus());
        assertEquals("LOCAL_VPS", row.getStorageProvider()); assertNotNull(row.getStorageSha256());
    }
    @Test void persistsAvailableOnlyAfterStorageReturnsVerifiedObject() throws Exception {
        var repository = mock(MediaRepository.class); var storage = mock(MediaStorage.class);
        var media = media(); when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(storage.store(anyString(), eq("image/png"), any(), eq(2L))).thenReturn(new MediaStorage.StoredObject("media/house-3/robot-7/event-11/media-9/photo.png", "image/png", 2, "a".repeat(64)));
        var service = service(repository, storage);
        var result = service.uploadFromGateway(7L, 9L, new MockMultipartFile("file", "photo.png", "image/png", new byte[]{1,2}));
        assertEquals("AVAILABLE", result.uploadStatus()); assertEquals("LOCAL_VPS", media.getStorageProvider());
        assertEquals("a".repeat(64), media.getStorageSha256()); assertEquals(2L, media.getStorageSizeBytes());
        assertNull(media.getStorageMigratedAt()); assertEquals(1, media.getUploadAttempt());
        verify(storage).store(startsWith("media/house-3/robot-7/event-"), eq("image/png"), any(), eq(2L));
    }

    @Test void persistsFailedAndDoesNotMarkAvailableOnStorageError() throws Exception {
        var repository = mock(MediaRepository.class); var storage = mock(MediaStorage.class);
        var media = media(); when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(storage.store(anyString(), anyString(), any(), anyLong())).thenThrow(new IOException("disk full"));
        assertThrows(ApiException.class, () -> service(repository, storage).uploadFromGateway(7L, 9L,
                new MockMultipartFile("file", "photo.png", "image/png", new byte[]{1})));
        assertEquals("FAILED", media.getUploadStatus()); assertEquals(1, media.getUploadAttempt());
    }

    @Test void retryForAvailableMediaRequiresMatchingStoredContent() throws Exception {
        var repository=mock(MediaRepository.class);var storage=mock(MediaStorage.class);var media=media();
        media.setUploadStatus("AVAILABLE");media.setStorageProvider("LOCAL_VPS");media.setObjectKey("media/house-3/robot-7/event-11/media-9/photo.png");media.setStorageSha256("b".repeat(64));
        when(repository.lockById(9L)).thenReturn(Optional.of(media));when(repository.save(any())).thenAnswer(i->i.getArgument(0));
        when(storage.exists(media.getObjectKey())).thenReturn(true);
        when(storage.store(anyString(),anyString(),any(),anyLong())).thenReturn(new MediaStorage.StoredObject(media.getObjectKey(),"image/png",1,"a".repeat(64)));
        assertThrows(ApiException.class,()->service(repository,storage).uploadFromGateway(7L,9L,new MockMultipartFile("file","photo.png","image/png",new byte[]{1})));
    }

    @Test void availableMediaWithMissingFileCannotPublishRetry() throws Exception {
        var repository=mock(MediaRepository.class); var storage=mock(MediaStorage.class); var media=media();
        media.setUploadStatus("AVAILABLE"); media.setStorageProvider("LOCAL_VPS"); media.setObjectKey("media/house-3/robot-7/event-11/media-9/photo.png");
        when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(repository.save(any())).thenAnswer(i->i.getArgument(0));
        when(storage.exists(media.getObjectKey())).thenReturn(false);
        assertThrows(ApiException.class,()->service(repository,storage).uploadFromGateway(7L,9L,new MockMultipartFile("file","photo.png","image/png",new byte[]{1})));
        assertEquals("MISSING", media.getUploadStatus()); verify(storage, never()).store(anyString(),anyString(),any(),anyLong());
    }

    @Test void retryStorageFailureDoesNotDowngradeAvailableMetadata() throws Exception {
        var repository=mock(MediaRepository.class); var storage=mock(MediaStorage.class); var media=media();
        media.setUploadStatus("AVAILABLE"); media.setStorageProvider("LOCAL_VPS"); media.setObjectKey("media/house-3/robot-7/event-11/media-9/photo.png");
        when(repository.lockById(9L)).thenReturn(Optional.of(media)); when(storage.exists(media.getObjectKey())).thenReturn(true);
        when(storage.store(anyString(),anyString(),any(),anyLong())).thenThrow(new IOException("unavailable"));
        assertThrows(ApiException.class,()->service(repository,storage).uploadFromGateway(7L,9L,new MockMultipartFile("file","photo.png","image/png",new byte[]{1})));
        assertEquals("AVAILABLE",media.getUploadStatus());
    }

    private MediaUploadService service(MediaRepository repository, MediaStorage storage) {
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(i -> new org.springframework.transaction.support.SimpleTransactionStatus());
        return new MediaUploadService(repository, storage, mock(com.hsmibot.alert.repository.AlertRepository.class),
                mock(com.hsmibot.mission.repository.MissionEventRepository.class), mock(com.hsmibot.house.service.HousePolicyService.class),
                new com.hsmibot.media.service.MediaOperationLock(), manager, 1024);
    }
    private Media media() {
        var robot=new Robot();robot.setRobotId(7L);var house=new House();house.setHouseId(3L);robot.setHouse(house);
        var event=new MissionEvent();event.setMissionEventId(11L);event.setRobot(robot);
        var media=new Media();media.setMediaId(9L);media.setMissionEvent(event);media.setMediaType("IMAGE");media.setMimeType("image/png");media.setFileName("photo.png");media.setUploadStatus("PENDING");return media;
    }
}
