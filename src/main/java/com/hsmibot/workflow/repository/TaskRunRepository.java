package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.TaskRun; import org.springframework.data.jpa.repository.JpaRepository; import java.util.*;
public interface TaskRunRepository extends JpaRepository<TaskRun,Long> { List<TaskRun> findByWorkflowRunRunIdOrderBySequenceNoAsc(Long id); }
