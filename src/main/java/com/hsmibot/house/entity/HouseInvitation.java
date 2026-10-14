package com.hsmibot.house.entity;
import jakarta.persistence.*;
import lombok.*;
import com.hsmibot.common.entity.AuditableEntity;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="house_invitation")
public class HouseInvitation extends AuditableEntity {
@Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="invitation_id") private Long invitationId;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="house_id", nullable=false) private House house;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="invited_by_member_id", nullable=false) private HouseMember invitedBy;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="target_member_id") private HouseMember targetMember;
@Column(nullable=false) private String invitedEmail;
@Enumerated(EnumType.STRING) @Column(nullable=false) private InvitationStatus status;
@Enumerated(EnumType.STRING) @Column(nullable=false) private DeliveryStatus emailDeliveryStatus;
@Column(nullable=false) private java.time.Instant expiresAt;
private java.time.Instant acceptedAt;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="accepted_by_account_id") private com.hsmibot.account.entity.Account acceptedBy;
private java.time.Instant resolvedAt;
private java.time.Instant lastEmailAttemptAt;
private java.time.Instant emailSentAt;
}
