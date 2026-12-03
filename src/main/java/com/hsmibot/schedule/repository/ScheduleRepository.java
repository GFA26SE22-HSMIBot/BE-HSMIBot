package com.hsmibot.schedule.repository;
import com.hsmibot.schedule.entity.Schedule; import org.springframework.data.domain.*; import org.springframework.data.jpa.repository.*; import org.springframework.data.repository.query.Param; import java.time.LocalDateTime; import java.util.*;
public interface ScheduleRepository extends JpaRepository<Schedule,Long>, JpaSpecificationExecutor<Schedule> {
 Page<Schedule> findByHouseHouseId(Long houseId,Pageable pageable); Optional<Schedule> findByHouseHouseIdAndScheduleId(Long houseId,Long scheduleId);
 default List<Schedule> lockDue(LocalDateTime now, int limit) {
     return lockDueUtc(now.toString(), limit);
 }

 // The bound text is an ISO UTC wall time, so the native JDBC timestamp binder cannot shift it.
 @Query(value="""
     select * from schedule
       where enabled=true and status='ACTIVE' and next_run_at <= cast(:now as timestamp)
       order by next_run_at, schedule_id limit :limit for update skip locked
     """, nativeQuery=true)
 List<Schedule> lockDueUtc(@Param("now") String now, @Param("limit") int limit);

 @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
 @Query("select s from Schedule s where s.house.houseId=:houseId and s.scheduleId=:scheduleId")
 Optional<Schedule> lockInHouse(@Param("houseId") Long houseId, @Param("scheduleId") Long scheduleId);

 @Query("""
     select s from Schedule s where s.house.houseId=:houseId and s.enabled=true and s.status='ACTIVE'
       and s.nextRunAt is not null and (s.robotId=:robotId or (:includeLegacy=true and s.robotId is null))
     order by s.scheduleId
     """)
 List<Schedule> activeForRobot(@Param("houseId") Long houseId, @Param("robotId") Long robotId,
                               @Param("includeLegacy") boolean includeLegacy);
}
