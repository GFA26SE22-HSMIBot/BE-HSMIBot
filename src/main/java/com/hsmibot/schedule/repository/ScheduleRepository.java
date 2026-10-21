package com.hsmibot.schedule.repository;
import com.hsmibot.schedule.entity.Schedule; import org.springframework.data.domain.*; import org.springframework.data.jpa.repository.*; import org.springframework.data.repository.query.Param; import java.time.LocalDateTime; import java.util.*;
public interface ScheduleRepository extends JpaRepository<Schedule,Long> {
 Page<Schedule> findByHouseHouseId(Long houseId,Pageable pageable); Optional<Schedule> findByHouseHouseIdAndScheduleId(Long houseId,Long scheduleId);
 @Query(value="select * from schedule where enabled=true and status='ACTIVE' and next_run_at is not null and next_run_at <= :now order by next_run_at limit :limit for update skip locked",nativeQuery=true) List<Schedule> lockDue(@Param("now") LocalDateTime now,@Param("limit") int limit);
}
