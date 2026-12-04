package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.entity.Media;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.robot.entity.Robot;
import org.springframework.http.HttpStatus;
import java.util.Objects;

/** Validates agreement of currently observed ownership paths. Does not lock those paths. */
final class MediaOwnershipValidator {
    private MediaOwnershipValidator() {}
    static long requireRobotHouse(Media media,long robotId) {
        var capture=media.getCaptureRequest();
        if(capture!=null) {
            if(media.getMissionEvent()!=null || media.getAlert()!=null || capture.getRobot()==null
                    || capture.getHouse()==null)throw invalid();
            if(!Objects.equals(capture.getRobot().getRobotId(),robotId))throw mismatch();
            if(!"LOCAL_READY".equals(capture.getStatus()))throw new ApiException(HttpStatus.CONFLICT,"CAPTURE_NOT_LOCAL_READY","Pi has not confirmed the captured file.");
            // Ownership is the immutable capture snapshot, not the Robot's mutable current House.
            return capture.getHouse().getHouseId();
        }
        MissionEvent direct=media.getMissionEvent();
        var alert=media.getAlert();
        MissionEvent alertEvent=alert==null?null:alert.getMissionEvent();
        if(direct!=null && alertEvent!=null && !Objects.equals(direct.getMissionEventId(),alertEvent.getMissionEventId()))throw invalid();
        MissionEvent event=direct!=null?direct:alertEvent;
        if(event==null)throw mismatch();
        var step=event.getMissionStep();
        if(step!=null && (event.getMission()==null || step.getMissionTask()==null
                || step.getMissionTask().getMission()==null
                || !Objects.equals(event.getMission().getMissionId(),step.getMissionTask().getMission().getMissionId())
                || event.getMission().getMissionId()==null))throw invalid();
        Robot eventRobot=event.getRobot();
        Robot missionRobot=event.getMission()==null?null:event.getMission().getRobot();
        if(eventRobot!=null && missionRobot!=null && !Objects.equals(eventRobot.getRobotId(),missionRobot.getRobotId()))throw invalid();
        Robot resolved=eventRobot!=null?eventRobot:missionRobot;
        if(resolved==null || !Objects.equals(resolved.getRobotId(),robotId))
            throw mismatch();
        Long robotHouse=resolved.getHouse()==null?null:resolved.getHouse().getHouseId();
        Long alertHouse=alert==null||alert.getHouse()==null?null:alert.getHouse().getHouseId();
        if(robotHouse==null || (alert!=null && (alertHouse==null || !Objects.equals(robotHouse,alertHouse))))throw invalid();
        return robotHouse;
    }
    static long requireRobotHouse(Media media,long robotId,
            com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents) {
        return requireRobotHouse(media, robotId, liveEvents, null);
    }

    static long requireRobotHouse(Media media,long robotId,
            com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
            com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents) {
        return requireRobotHouse(media,robotId,liveEvents,liveFireEvents,null);
    }
    static long requireRobotHouse(Media media,long robotId,
            com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
            com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents,
            org.springframework.jdbc.core.JdbcTemplate jdbc) {
        if(jdbc!=null && media.getMediaId()!=null && media.getAlert()!=null
                && "PERSON_DETECTED".equals(media.getAlert().getAlertType())) {
            var person=jdbc.query("""
                SELECT a.house_id,o.robot_id,o.alert_id FROM alert_observation o
                JOIN alert a ON a.alert_id=o.alert_id
                WHERE o.source_type='PERSON_DETECTED'
                  AND (o.media_id=? OR o.video_media_id=?)
                """,(rs,n)->new Long[]{rs.getLong(1),rs.getLong(2),rs.getLong(3)},
                    media.getMediaId(),media.getMediaId());
            if(!person.isEmpty()) {
                var event=person.get(0);
                if(!Objects.equals(event[1],robotId) || media.getAlert()==null
                        || !Objects.equals(media.getAlert().getAlertId(),event[2])
                        || media.getAlert().getHouse()==null
                        || !Objects.equals(media.getAlert().getHouse().getHouseId(),event[0]))throw mismatch();
                return event[0];
            }
        }
        if(media.getCaptureRequest()==null && media.getMissionEvent()==null && media.getAlert()==null) {
            if(liveEvents!=null) {
                var event=liveEvents.findFirstByMediaId(media.getMediaId()).orElse(null);
                if(event!=null) {
                    if(!Objects.equals(event.getRobotId(),robotId) || event.getHouseId()==null)throw mismatch();
                    return event.getHouseId();
                }
            }
            if(liveFireEvents!=null) {
                var fire=liveFireEvents.findFirstByAnyLinkedMediaId(media.getMediaId())
                        .or(()->liveFireEvents.findFirstByMediaId(media.getMediaId()))
                        .orElseThrow(MediaOwnershipValidator::invalid);
                if(!Objects.equals(fire.getRobotId(),robotId) || fire.getHouseId()==null)throw mismatch();
                return fire.getHouseId();
            }
            if(liveEvents!=null) throw invalid();
        }
        return requireRobotHouse(media,robotId);
    }
    private static ApiException mismatch(){return new ApiException(HttpStatus.FORBIDDEN,"MEDIA_ROBOT_MISMATCH","Media không thuộc Robot này.");}
    private static ApiException invalid(){return new ApiException(HttpStatus.FORBIDDEN,"MEDIA_ASSOCIATION_INVALID","Không xác minh được quan hệ ownership của media.");}
}
