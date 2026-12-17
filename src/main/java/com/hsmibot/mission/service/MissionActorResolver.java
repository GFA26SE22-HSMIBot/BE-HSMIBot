package com.hsmibot.mission.service;

import com.hsmibot.account.entity.Account;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.Mission;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Resolves the customer-facing actor label for Missions using HouseMember.displayName
 * with fallback to Account.fullName, hiding actor identity for scheduled runs.
 */
@Component
@RequiredArgsConstructor
public class MissionActorResolver {
    private final HouseMemberRepository members;

    public MissionDtos.View toView(Mission m) {
        return toView(m, null);
    }

    public MissionDtos.View toView(Mission m, String executionPhase) {
        Long houseId = m.getRobot().getHouse().getHouseId();
        Long actorId = null;
        String actorName = null;
        if (!isScheduled(m.getTriggerType())) {
            Account requester = m.getRequestedBy();
            if (requester != null) {
                actorId = requester.getAccountId();
                String memberName = actorId == null ? null : members.findByHouseHouseIdAndAccountAccountId(houseId, actorId)
                    .map(HouseMember::getDisplayName)
                    .map(MissionActorResolver::clean)
                    .orElse(null);
                actorName = memberName != null ? memberName : clean(requester.getFullName());
            }
        }
        return new MissionDtos.View(
            m.getMissionId(),
            houseId,
            m.getRobot().getRobotId(),
            m.getMissionName(),
            m.getStatus(),
            m.getTriggerType(),
            m.getCreatedAt(),
            m.getStartedAt(),
            m.getCompletedAt(),
            m.getCancelledAt(),
            m.getErrorMessage(),
            executionPhase,
            actorId,
            actorName
        );
    }

    public Page<MissionDtos.View> enrichPage(Long houseId, Page<MissionDtos.View> page) {
        if (page.isEmpty()) {
            return page;
        }
        var actorIds = page.stream()
                .filter(view -> !isScheduled(view.triggerType()))
                .map(MissionDtos.View::requestedByAccountId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, String> displayNames = new HashMap<>();
        if (!actorIds.isEmpty()) {
            for (var member : members.findMemberNames(houseId, actorIds)) {
                String name = clean(member.getDisplayName());
                if (name != null) displayNames.putIfAbsent(member.getAccountId(), name);
            }
        }
        return page.map(v -> {
            if (isScheduled(v.triggerType())) {
                return new MissionDtos.View(
                    v.id(), v.houseId(), v.robotId(), v.name(), v.status(), v.triggerType(),
                    v.createdAt(), v.startedAt(), v.completedAt(), v.cancelledAt(), v.errorMessage(),
                    v.executionPhase(), null, null
                );
            }
            Long actorId = v.requestedByAccountId();
            String resolved = actorId == null ? null : displayNames.getOrDefault(actorId, clean(v.requestedByName()));
            return new MissionDtos.View(
                v.id(), v.houseId(), v.robotId(), v.name(), v.status(), v.triggerType(),
                v.createdAt(), v.startedAt(), v.completedAt(), v.cancelledAt(), v.errorMessage(),
                v.executionPhase(), actorId, resolved
            );
        });
    }

    public static boolean isScheduled(String triggerType) {
        if (triggerType == null) return false;
        String upper = triggerType.trim().toUpperCase(java.util.Locale.ROOT);
        return "SCHEDULE".equals(upper) || "SCHEDULED".equals(upper);
    }

    private static String clean(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
