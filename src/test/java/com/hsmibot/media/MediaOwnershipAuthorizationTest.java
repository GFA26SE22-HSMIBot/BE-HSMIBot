package com.hsmibot.media;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaUploadService;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.robot.entity.Robot;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaOwnershipAuthorizationTest {
    @Test void conflictingAlertAndEventHousesCannotReadMedia() throws Exception {
        var alertHouse=new House(); alertHouse.setHouseId(1L);
        var robotHouse=new House(); robotHouse.setHouseId(2L);
        var robot=new Robot(); robot.setRobotId(7L); robot.setHouse(robotHouse);
        var event=new MissionEvent(); event.setMissionEventId(11L); event.setRobot(robot);
        var alert=new Alert(); alert.setAlertId(10L); alert.setHouse(alertHouse); alert.setMissionEvent(event);
        var media=new Media(); media.setMediaId(9L); media.setAlert(alert); media.setMissionEvent(event);
        media.setUploadStatus("AVAILABLE"); media.setStorageProvider("LOCAL_VPS"); media.setObjectKey("media/object");
        var repository=mock(MediaRepository.class); var storage=mock(MediaStorage.class);
        var alerts=mock(AlertRepository.class); var events=mock(MissionEventRepository.class);
        var policies=mock(HousePolicyService.class); var manager=mock(PlatformTransactionManager.class);
        when(repository.lockById(9L)).thenReturn(Optional.of(media));
        when(alerts.findAccessible(10L,5L)).thenReturn(Optional.of(alert));
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var service=new MediaUploadService(repository,storage,alerts,events,policies,new MediaOperationLock(),manager,1024);
        assertThrows(ResourceNotFoundException.class,()->service.download(5L,9L));
        verify(storage,never()).open(anyString());
        verifyNoInteractions(policies);
    }
}
