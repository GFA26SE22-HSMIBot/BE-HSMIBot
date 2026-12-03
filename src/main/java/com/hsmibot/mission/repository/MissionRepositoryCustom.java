package com.hsmibot.mission.repository;

import com.hsmibot.mission.api.MissionDtos;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.time.LocalDateTime;

public interface MissionRepositoryCustom {
    Page<MissionDtos.View> searchViews(Long houseId, String status, Long robotId,
                                       LocalDateTime from, LocalDateTime to, Pageable page);
}
