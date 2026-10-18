package com.hsmibot.alert.repository;
import com.hsmibot.alert.entity.Alert;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Optional;
public interface AlertRepository extends JpaRepository<Alert,Long> {
    Optional<Alert> findByMissionEventMissionEventId(Long missionEventId);
    String ACCESS="select a from Alert a left join a.missionEvent e left join e.mission mi left join mi.robot r left join a.zone z left join z.map map " +
        "where exists (select hm.houseMemberId from HouseMember hm where hm.house.houseId=coalesce(r.house.houseId,map.house.houseId) " +
        "and hm.account.accountId=:accountId and hm.account.systemRole=com.hsmibot.account.entity.SystemRole.USER " +
        "and hm.status=com.hsmibot.house.entity.MemberStatus.ACTIVE and hm.house.status='ACTIVE' " +
        "and (hm.role=com.hsmibot.house.entity.MemberRole.OWNER or exists (select p.houseId from HouseAccessPolicy p where p.houseId=hm.house.houseId and p.memberHistoryEnabled=true))) ";
    @Query(ACCESS+"and a.alertId=:alertId")
    Optional<Alert> findAccessible(@Param("alertId") Long alertId,@Param("accountId") Long accountId);
    @Query(ACCESS+"and (:houseId is null or coalesce(r.house.houseId,map.house.houseId)=:houseId) " +
        "and (:type is null or a.alertType=:type) and (:severity is null or a.severity=:severity) and (:status is null or a.status=:status) " +
        "and (:from is null or a.createdAt>=:from) and (:to is null or a.createdAt<:to) " +
        "and (:unread is null or (:unread=true and not exists(select ar.alertRecipientId from AlertRecipient ar where ar.alert=a and ar.houseMember.account.accountId=:accountId and ar.readAt is not null)) " +
        "or (:unread=false and exists(select ar.alertRecipientId from AlertRecipient ar where ar.alert=a and ar.houseMember.account.accountId=:accountId and ar.readAt is not null)))")
    Page<Alert> findForAccount(@Param("accountId") Long accountId,@Param("houseId") Long houseId,@Param("type") String type,@Param("severity") String severity,@Param("status") String status,@Param("from") LocalDateTime from,@Param("to") LocalDateTime to,@Param("unread") Boolean unread,Pageable page);
}
