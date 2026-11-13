package com.hsmibot.house.service;

import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.dto.HouseDtos.*;
import com.hsmibot.auth.service.*;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class InvitationService {
 private final HouseAccess access;
 private final HouseService houseService;
 private final HouseInvitationRepository invites;
 private final HouseMemberRepository members;
 private final RateLimitService limits;
 private final EmailService mail;
 private final Clock clock;
 private final TransactionTemplate tx;
 private final HouseRealtimePublisher realtime;
 public InvitationService(HouseAccess access,HouseService houseService,HouseInvitationRepository invites,
   HouseMemberRepository members,RateLimitService limits,EmailService mail,Clock clock,PlatformTransactionManager manager,
   HouseRealtimePublisher realtime) {
   this.access=access;this.houseService=houseService;this.invites=invites;this.members=members;
   this.limits=limits;this.mail=mail;this.clock=clock;this.tx=new TransactionTemplate(manager);
   this.realtime=realtime;
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private HouseInvitation lookup(Long iid) {
   if(iid==null||iid<=0) throw error(400,"INVALID_REQUEST","ID phải là số dương.");
   return invites.findById(iid).orElseThrow(()->error(404,"INVITATION_NOT_FOUND","Không tìm thấy lời mời."));
 }
 private HouseInvitation ownerInvite(Long id,Long hid,Long iid) {
   access.lock(hid);access.owner(id,hid);var i=lookup(iid);
   if(!i.getHouse().getHouseId().equals(hid)) throw error(404,"INVITATION_NOT_FOUND","Không tìm thấy lời mời trong nhà.");
   return i;
 }
 private void pending(HouseInvitation i) {
   if(!i.getExpiresAt().isAfter(clock.instant())) throw error(409,"INVITATION_EXPIRED","Lời mời đã hết hạn.");
   if(i.getStatus()!=InvitationStatus.PENDING) throw error(409,"INVITATION_NOT_PENDING","Lời mời đã kết thúc.");
 }
 public InvitationView create(Long id,Long hid,InviteWrite b) {
   Long iid=tx.execute(s->{
     var h=access.lock(hid);var owner=access.owner(id,hid);
     invites.expireHouse(hid,clock.instant());invites.flush();
     var existing=members.findByHouseHouseIdAndAccountAccountId(hid,id).orElseThrow();
     if(b.email().equals(existing.getAccount().getEmail())) throw error(409,"MEMBER_ALREADY_ACTIVE","Không được mời chính OWNER.");
     var target=b.targetMemberId()==null?null:access.target(hid,b.targetMemberId());
     var invitedMembership=members.findByHouseHouseIdAndAccountEmail(hid,b.email()).orElse(null);
     if(invitedMembership!=null&&invitedMembership.getStatus()==MemberStatus.ACTIVE)
       throw error(409,"MEMBER_ALREADY_ACTIVE","Account đã tham gia nhà.");
     if(target!=null&&invitedMembership!=null)
       throw error(409,"INVITATION_TARGET_UNAVAILABLE","Account đã có lịch sử membership trong nhà.");
     if(target!=null&&(target.getAccount()!=null||target.getStatus()!=MemberStatus.ACTIVE||target.getRole()!=MemberRole.MEMBER))
       throw error(409,"INVITATION_TARGET_UNAVAILABLE","Thành viên đích không còn phù hợp để liên kết.");
     for(var i:invites.findByHouseHouseIdAndStatus(hid,InvitationStatus.PENDING))
       if(i.getInvitedEmail().equals(b.email())||(target!=null&&i.getTargetMember()!=null&&i.getTargetMember().getHouseMemberId().equals(target.getHouseMemberId())))
         throw error(409,"INVITATION_ALREADY_PENDING","Đã có lời mời đang chờ cho email hoặc hồ sơ này.");
     // Avoid looking up arbitrary email identities in responses; membership duplication is also checked at accept.
     var i=new HouseInvitation();i.setHouse(h);i.setInvitedBy(owner);i.setTargetMember(target);i.setInvitedEmail(b.email());
     i.setStatus(InvitationStatus.PENDING);i.setEmailDeliveryStatus(DeliveryStatus.PENDING);
     i.setExpiresAt(clock.instant().plus(Duration.ofDays(7)));i.setCreatedAt(now());i.setUpdatedAt(now());
     return invites.saveAndFlush(i).getInvitationId();
   });
   try {send(id,hid,iid);} catch(ApiException failure) {
     if(!Set.of("EMAIL_SERVICE_UNAVAILABLE","INVITATION_RATE_LIMITED").contains(failure.code())) throw failure;
     tx.executeWithoutResult(s->{var i=ownerInvite(id,hid,iid);i.setEmailDeliveryStatus(DeliveryStatus.FAILED);i.setUpdatedAt(now());invites.save(i);});
   }
   realtime.memberEvent(hid, "invitation.created", Map.of("invitationId", iid, "email", b.email()));
   return tx.execute(s->InvitationView.of(ownerInvite(id,hid,iid),clock.instant()));
 }
 private record MailRequest(String email,String name) {}
 public InvitationView send(Long id,Long hid,Long iid) {
   // Authorize before consuming persistent budgets.
   tx.executeWithoutResult(s->{pending(ownerInvite(id,hid,iid));});
   limits.consume("house-invite-owner",id.toString(),30,Duration.ofHours(1),"INVITATION_RATE_LIMITED");
   limits.consume("house-invite-id",iid.toString(),5,Duration.ofHours(1),"INVITATION_RATE_LIMITED");
   var request=tx.execute(s->{
     var i=ownerInvite(id,hid,iid);pending(i);
     if(i.getLastEmailAttemptAt()!=null&&i.getLastEmailAttemptAt().plusSeconds(60).isAfter(clock.instant()))
       throw error(429,"INVITATION_RATE_LIMITED","Vui lòng chờ 60 giây trước khi gửi lại.");
     i.setLastEmailAttemptAt(clock.instant());i.setEmailDeliveryStatus(DeliveryStatus.PENDING);i.setUpdatedAt(now());invites.save(i);
     return new MailRequest(i.getInvitedEmail(),i.getHouse().getHouseName());
   });
   boolean sent;
   try {mail.sendHouseInvitation(request.email(),iid,request.name());sent=true;}
   catch(ApiException failure) {sent=false;}
   final boolean success=sent;
   var view=tx.execute(s->{
     // Delivery can finish after revocation/expiry; it never changes invitation business status.
     access.lock(hid);var i=lookupFresh(iid);
     i.setEmailDeliveryStatus(success?DeliveryStatus.SENT:DeliveryStatus.FAILED);
     if(success)i.setEmailSentAt(clock.instant());
     i.setUpdatedAt(now());invites.save(i);return InvitationView.of(i,clock.instant());
   });
   if(!success) throw error(503,"EMAIL_SERVICE_UNAVAILABLE","Chưa gửi được email; lời mời trong ứng dụng vẫn được giữ.");
   return view;
 }
 public PageView<InvitationView> ownerList(Long id,Long hid,InvitationStatus status,int page,int size) {
   return tx.execute(s->{access.lock(hid);access.owner(id,hid);invites.expireHouse(hid,clock.instant());
     var pageable=HouseAccess.page(page,size);
     return PageView.of((status==null?invites.findByHouseHouseId(hid,pageable):
       invites.findByHouseHouseIdAndStatus(hid,status,pageable)).map(i->InvitationView.of(i,clock.instant())));
   });
 }
 public PageView<InvitationView> mine(Long id,InvitationStatus status,int page,int size) {
   return tx.execute(s->{var email=access.account(id).getEmail();invites.expireRecipient(email,clock.instant());
     var pageable=HouseAccess.page(page,size);
     return PageView.of((status==null?invites.findByInvitedEmail(email,pageable):
       invites.findByInvitedEmailAndStatus(email,status,pageable)).map(i->InvitationView.of(i,clock.instant())));
   });
 }
 public Accepted accept(Long id,Long iid) {
   return tx.execute(s->{
     var original=lookup(iid);var h=access.lock(original.getHouse().getHouseId());
     // Refresh after obtaining the house lock; another accept/revoke may have committed while waiting.
     invites.flush();
     var i=lookupFresh(iid);var a=access.account(id);recipient(i,a.getEmail());pending(i);
     access.owner(i.getInvitedBy().getAccount().getAccountId(),h.getHouseId());
     var existing=members.findByHouseHouseIdAndAccountAccountId(h.getHouseId(),id).orElse(null);
     if(existing!=null&&existing.getStatus()==MemberStatus.ACTIVE)
       throw error(409,"MEMBER_ALREADY_ACTIVE","Account đã tham gia nhà.");
     HouseMember m;
     if(i.getTargetMember()!=null) {
       m=access.target(h.getHouseId(),i.getTargetMember().getHouseMemberId());
       if(existing!=null||m.getAccount()!=null||m.getStatus()!=MemberStatus.ACTIVE||m.getRole()!=MemberRole.MEMBER)
         throw error(409,"INVITATION_TARGET_UNAVAILABLE","Hồ sơ đích không thể liên kết Account này.");
       m.setAccount(a);
     } else if(existing!=null) {
       m=existing;m.setStatus(MemberStatus.ACTIVE);m.setJoinedAt(now());m.setEndedAt(null);m.setEndedBy(null);
     } else {m=houseService.newMember(h,a,a.getFullName(),MemberRole.MEMBER);}
     m.setUpdatedAt(now());members.saveAndFlush(m);
     i.setStatus(InvitationStatus.ACCEPTED);i.setAcceptedBy(a);i.setAcceptedAt(clock.instant());i.setResolvedAt(clock.instant());
     i.setUpdatedAt(now());invites.save(i);
     realtime.memberEvent(h.getHouseId(), "invitation.accepted", Map.of(
         "invitationId", i.getInvitationId(),
         "houseMemberId", m.getHouseMemberId(),
         "displayName", m.getDisplayName()
     ));
     return new Accepted(InvitationView.of(i,clock.instant()),MemberView.of(m));
   });
 }
 @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager em;
 private HouseInvitation lookupFresh(Long iid) {var i=lookup(iid);em.refresh(i);return i;}
 private void recipient(HouseInvitation i,String email) {
   if(!i.getInvitedEmail().equals(email)) throw error(403,"INVITATION_EMAIL_MISMATCH","Lời mời không dành cho email của bạn.");
 }
 public InvitationView reject(Long id,Long iid) {
   return tx.execute(s->{var original=lookup(iid);access.lock(original.getHouse().getHouseId());
     var i=lookupFresh(iid);recipient(i,access.account(id).getEmail());pending(i);
     i.setStatus(InvitationStatus.REJECTED);i.setResolvedAt(clock.instant());i.setUpdatedAt(now());invites.save(i);
     realtime.memberEvent(original.getHouse().getHouseId(), "invitation.rejected", Map.of("invitationId", i.getInvitationId()));
     return InvitationView.of(i,clock.instant());
   });
 }
 public InvitationView revoke(Long id,Long hid,Long iid) {
   return tx.execute(s->{var i=ownerInvite(id,hid,iid);pending(i);
     i.setStatus(InvitationStatus.REVOKED);i.setResolvedAt(clock.instant());i.setUpdatedAt(now());invites.save(i);
     realtime.memberEvent(hid, "invitation.revoked", Map.of("invitationId", i.getInvitationId()));
     return InvitationView.of(i,clock.instant());
   });
 }
}