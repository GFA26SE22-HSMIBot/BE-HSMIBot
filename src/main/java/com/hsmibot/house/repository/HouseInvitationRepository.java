package com.hsmibot.house.repository;
import com.hsmibot.house.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface HouseInvitationRepository extends JpaRepository<HouseInvitation,Long> {
Page<HouseInvitation> findByInvitedEmail(String email, Pageable page);
Page<HouseInvitation> findByInvitedEmailAndStatus(String email, InvitationStatus status, Pageable page);
Page<HouseInvitation> findByHouseHouseId(Long house, Pageable page);
Page<HouseInvitation> findByHouseHouseIdAndStatus(Long house, InvitationStatus status, Pageable page);
List<HouseInvitation> findByHouseHouseIdAndStatus(Long house, InvitationStatus status);
@Modifying @Query("update HouseInvitation i set i.status=com.hsmibot.house.entity.InvitationStatus.EXPIRED, i.resolvedAt=:now where i.status=com.hsmibot.house.entity.InvitationStatus.PENDING and i.expiresAt<=:now")
int expire(@Param("now") java.time.Instant now);
@Modifying @Query("update HouseInvitation i set i.status=com.hsmibot.house.entity.InvitationStatus.EXPIRED, i.resolvedAt=:now where i.house.houseId=:hid and i.status=com.hsmibot.house.entity.InvitationStatus.PENDING and i.expiresAt<=:now")
int expireHouse(@Param("hid") Long hid,@Param("now") java.time.Instant now);
@Modifying @Query("update HouseInvitation i set i.status=com.hsmibot.house.entity.InvitationStatus.EXPIRED, i.resolvedAt=:now where i.invitedEmail=:email and i.status=com.hsmibot.house.entity.InvitationStatus.PENDING and i.expiresAt<=:now")
int expireRecipient(@Param("email") String email,@Param("now") java.time.Instant now);
}
