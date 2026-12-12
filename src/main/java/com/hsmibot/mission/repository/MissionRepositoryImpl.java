package com.hsmibot.mission.repository;

import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.Mission;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.support.PageableExecutionUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Projection queries for Mission listings that avoid reading large JSONB columns
 * (execution_snapshot, route_plan) and prevent lazy Robot/House queries.
 */
public class MissionRepositoryImpl implements MissionRepositoryCustom {
    @PersistenceContext
    private EntityManager em;

    @Override
    public Page<MissionDtos.View> searchViews(Long houseId, String status, Long robotId,
                                              LocalDateTime from, LocalDateTime to, Pageable page) {
        var cb = em.getCriteriaBuilder();
        CriteriaQuery<MissionDtos.View> cq = cb.createQuery(MissionDtos.View.class);
        Root<Mission> root = cq.from(Mission.class);
        Join<Object, Object> robot = root.join("robot");
        Join<Object, Object> requester = root.join("requestedBy", JoinType.LEFT);
        Path<Long> robotHouseId = robot.get("house").get("houseId");

        var predicates = buildPredicates(cb, root, robot, robotHouseId, houseId, status, robotId, from, to);
        cq.select(cb.construct(
            MissionDtos.View.class,
            root.get("missionId"),
            robotHouseId,
            robot.get("robotId"),
            root.get("missionName"),
            root.get("status"),
            root.get("triggerType"),
            root.get("createdAt"),
            root.get("startedAt"),
            root.get("completedAt"),
            root.get("cancelledAt"),
            root.get("errorMessage"),
            requester.get("accountId"),
            requester.get("fullName")
        ));
        cq.where(predicates.toArray(Predicate[]::new));
        var orders = toOrders(page == null ? Sort.unsorted() : page.getSort(), cb, root);
        if (!orders.isEmpty()) cq.orderBy(orders);

        var typed = em.createQuery(cq);
        if (page != null && page.isPaged()) {
            typed.setFirstResult((int) page.getOffset());
            typed.setMaxResults(page.getPageSize());
        }
        List<MissionDtos.View> content = typed.getResultList();

        return PageableExecutionUtils.getPage(content, page == null ? Pageable.unpaged() : page, () -> {
            CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
            Root<Mission> countRoot = countQuery.from(Mission.class);
            Join<Object, Object> countRobot = countRoot.join("robot");
            Path<Long> countHouseId = countRobot.get("house").get("houseId");
            var countPredicates = buildPredicates(cb, countRoot, countRobot, countHouseId, houseId, status, robotId, from, to);
            countQuery.select(cb.count(countRoot));
            countQuery.where(countPredicates.toArray(Predicate[]::new));
            return em.createQuery(countQuery).getSingleResult();
        });
    }

    private static List<Predicate> buildPredicates(CriteriaBuilder cb, Root<Mission> root,
                                                   Join<Object, Object> robot, Path<Long> robotHouseId,
                                                   Long houseId, String status, Long robotId,
                                                   LocalDateTime from, LocalDateTime to) {
        var predicates = new ArrayList<Predicate>();
        predicates.add(cb.equal(robotHouseId, houseId));
        if (status != null) predicates.add(cb.equal(root.get("status"), status));
        if (robotId != null) predicates.add(cb.equal(robot.get("robotId"), robotId));
        if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
        if (to != null) predicates.add(cb.lessThan(root.get("createdAt"), to));
        return predicates;
    }

    private static List<Order> toOrders(Sort sort, CriteriaBuilder cb, Root<Mission> root) {
        if (sort == null || sort.isUnsorted()) return List.of(cb.desc(root.get("missionId")));
        var orders = new ArrayList<Order>();
        boolean hasMissionId = false;
        Sort.Direction primaryDirection = Sort.Direction.DESC;
        for (var s : sort) {
            if (orders.isEmpty()) primaryDirection = s.getDirection();
            if ("missionId".equals(s.getProperty())) hasMissionId = true;
            Path<?> path = root;
            for (String part : s.getProperty().split("\\.")) path = path.get(part);
            orders.add(s.isAscending() ? cb.asc(path) : cb.desc(path));
        }
        if (!hasMissionId) {
            orders.add(primaryDirection.isAscending() ? cb.asc(root.get("missionId")) : cb.desc(root.get("missionId")));
        }
        return orders;
    }
}
