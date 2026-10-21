package com.hsmibot.schedule.repository;
import com.hsmibot.schedule.entity.ScheduleOutbox; import org.springframework.data.jpa.repository.JpaRepository;
public interface ScheduleOutboxRepository extends JpaRepository<ScheduleOutbox,Long> {}
