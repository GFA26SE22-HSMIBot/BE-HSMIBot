package com.hsmibot.house.service;

import com.hsmibot.account.entity.Account;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.dto.HouseDtos.*;
import com.hsmibot.house.config.SensorCatalog;
import com.hsmibot.face.repository.FaceProfileRepository;
import com.hsmibot.face.entity.FaceStatus;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

@Service @Transactional
public class HouseService {
 private final HouseAccess access;
 private final HouseRepository houses;
 private final HouseMemberRepository members;
 private final AwayModeRepository away;
 private final SensorThresholdRepository thresholds;
 private final com.hsmibot.environment.repository.EnvironmentEpisodeRepository environmentEpisodes;
 private final HouseInvitationRepository invitations;
 private final FaceProfileRepository profiles;
 private final SensorCatalog catalog;
 private final Clock clock;
 private final com.hsmibot.robot.service.TeleopService teleop;
 private final HouseRealtimePublisher realtime;

 public HouseService(HouseAccess access,HouseRepository houses,HouseMemberRepository members,
   AwayModeRepository away,SensorThresholdRepository thresholds,HouseInvitationRepository invitations,
   FaceProfileRepository profiles,SensorCatalog catalog,Clock clock,com.hsmibot.robot.service.TeleopService teleop,
   com.hsmibot.environment.repository.EnvironmentEpisodeRepository environmentEpisodes,
   HouseRealtimePublisher realtime) {
   this.access=access;this.houses=houses;this.members=members;this.away=away;this.thresholds=thresholds;
   this.invitations=invitations;this.profiles=profiles;this.catalog=catalog;this.clock=clock;this.teleop=teleop;
   this.realtime=realtime;
   this.environmentEpisodes=environmentEpisodes;
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 public Detail create(Long id,HouseWrite body) {
   var a=access.account(id);var h=new House();h.setOwnerAccount(a);h.setStatus("ACTIVE");
   h.setHouseName(body.houseName());h.setAddress(body.address());h.setDescription(body.description());
   h.setCreatedAt(now());h.setUpdatedAt(now());houses.saveAndFlush(h);
   var m=newMember(h,a,a.getFullName(),MemberRole.OWNER);
   defaultAway(h);
   return new Detail(HouseView.of(h),MemberView.of(m));
 }
 public HouseMember newMember(House h,Account a,String name,MemberRole role) {
   var m=new HouseMember();m.setHouse(h);m.setAccount(a);m.setDisplayName(name);m.setRole(role);
   m.setStatus(MemberStatus.ACTIVE);m.setJoinedAt(now());m.setCreatedAt(now());m.setUpdatedAt(now());
   return members.saveAndFlush(m);
 }
 public PageView<Detail> mine(Long id,int page,int size) {
   access.account(id);return PageView.of(houses.mine(id,HouseAccess.page(page,size))
     .map(h->new Detail(HouseView.of(h),MemberView.of(access.member(id,h.getHouseId())))));
 }
 public Detail get(Long id,Long hid) {
   var h=access.lock(hid);return new Detail(HouseView.of(h),MemberView.of(access.member(id,hid)));
 }
 public HouseView update(Long id,Long hid,HouseWrite body) {
   var h=access.lock(hid);access.owner(id,hid);
   h.setHouseName(body.houseName());h.setAddress(body.address());h.setDescription(body.description());h.setUpdatedAt(now());
   return HouseView.of(houses.save(h));
 }
 public PageView<MemberView> members(Long id,Long hid,MemberStatus status,int page,int size) {
   access.lock(hid);var caller=access.member(id,hid);var pageable=HouseAccess.page(page,size);
   if(caller.getRole()!=MemberRole.OWNER) {
     if(status!=null&&status!=MemberStatus.ACTIVE) throw error(403,"HOUSE_OWNER_REQUIRED","Chỉ OWNER được xem lịch sử thành viên.");
     status=MemberStatus.ACTIVE;
   }
   return PageView.of((status==null?members.findByHouseHouseId(hid,pageable):
     members.findByHouseHouseIdAndStatus(hid,status,pageable)).map(MemberView::of));
 }
 public MemberView member(Long id,Long hid,Long mid) {
   access.lock(hid);var caller=access.member(id,hid);var target=access.target(hid,mid);
   if(caller.getRole()!=MemberRole.OWNER&&target.getStatus()!=MemberStatus.ACTIVE)
     throw error(403,"HOUSE_OWNER_REQUIRED","Chỉ OWNER được xem lịch sử thành viên.");
   return MemberView.of(target);
 }
 public MemberView add(Long id,Long hid,MemberWrite body) {
   var h=access.lock(hid);access.owner(id,hid);
   var member = newMember(h,null,body.displayName(),MemberRole.MEMBER);
   realtime.memberEvent(hid, "member.added", Map.of("houseMemberId", member.getHouseMemberId(), "displayName", member.getDisplayName()));
   return MemberView.of(member);
 }
 public MemberView rename(Long id,Long hid,Long mid,MemberWrite body) {
   access.lock(hid);var caller=access.member(id,hid);var target=access.target(hid,mid);
   if(caller.getRole()!=MemberRole.OWNER&&!caller.getHouseMemberId().equals(mid))
     throw error(403,"HOUSE_OWNER_REQUIRED","Bạn chỉ được sửa tên của mình.");
   active(target);target.setDisplayName(body.displayName());target.setUpdatedAt(now());
   var saved = members.save(target);
   realtime.memberEvent(hid, "member.renamed", Map.of("houseMemberId", saved.getHouseMemberId(), "displayName", saved.getDisplayName()));
   return MemberView.of(saved);
 }
 public MemberView leave(Long id,Long hid) {
   access.lock(hid);return end(id,hid,access.member(id,hid),MemberStatus.LEFT);
 }
 public MemberView remove(Long id,Long hid,Long mid) {
   access.lock(hid);access.owner(id,hid);return end(id,hid,access.target(hid,mid),MemberStatus.REMOVED);
 }
 private MemberView end(Long id,Long hid,HouseMember m,MemberStatus status) {
   if(m.getRole()==MemberRole.OWNER) throw error(409,"HOUSE_OWNER_PROTECTED","Không được rời hoặc loại OWNER.");
   if(m.getStatus()==MemberStatus.ACTIVE) {
     m.setStatus(status);m.setEndedAt(clock.instant());m.setEndedBy(access.account(id));m.setUpdatedAt(now());members.save(m);
     if(m.getAccount()!=null) teleop.accessRevoked(m.getAccount().getAccountId(),hid);
     profiles.findByHouseMemberHouseMemberId(m.getHouseMemberId()).ifPresent(p->{
       p.setStatus(FaceStatus.INACTIVE);p.setRequiresOwnerActivation(true);p.setUpdatedAt(now());profiles.save(p);
     });
     for(var i:invitations.findByHouseHouseIdAndStatus(hid,InvitationStatus.PENDING)) {
       if(i.getTargetMember()!=null&&i.getTargetMember().getHouseMemberId().equals(m.getHouseMemberId())) {
         i.setStatus(InvitationStatus.REVOKED);i.setResolvedAt(clock.instant());i.setUpdatedAt(now());invitations.save(i);
       }
     }
     realtime.memberEvent(hid, "member.removed", Map.of("houseMemberId", m.getHouseMemberId(), "status", status.name()));
   }
   return MemberView.of(m);
 }
 public static void active(HouseMember m) {
   if(m.getStatus()!=MemberStatus.ACTIVE) throw error(409,"MEMBER_NOT_ACTIVE","Thành viên không hoạt động.");
 }
 private AwayMode defaultAway(House h) {
   var a=new AwayMode();a.setHouse(h);a.setEnabled(false);a.setMovementDetectionEnabled(false);
   a.setIntrusionDetectionEnabled(false);a.setFireDetectionEnabled(false);a.setNotificationEnabled(false);
   a.setCreatedAt(now());a.setUpdatedAt(now());return away.saveAndFlush(a);
 }
 public AwayView away(Long id,Long hid) {
   var h=access.lock(hid);access.member(id,hid);
   return AwayView.of(away.findByHouseHouseId(hid).orElseGet(()->defaultAway(h)));
 }
 public AwayView away(Long id,Long hid,AwayWrite b) {
   var h=access.lock(hid);access.owner(id,hid);
   if((b.startTime()==null)!=(b.endTime()==null)||(b.startTime()!=null&&b.startTime().equals(b.endTime())))
     throw error(400,"INVALID_TIME_RANGE","Giờ bắt đầu/kết thúc phải cùng có giá trị và khác nhau.");
   try {ZoneId.of(b.timezone());} catch(DateTimeException invalid) {throw error(400,"INVALID_TIME_RANGE","Múi giờ không hợp lệ.");}
   var a=away.findByHouseHouseId(hid).orElseGet(()->defaultAway(h));
   a.setEnabled(b.enabled());a.setStartTime(b.startTime());a.setEndTime(b.endTime());a.setTimezone(b.timezone());
   a.setMovementDetectionEnabled(b.movementDetectionEnabled());a.setIntrusionDetectionEnabled(b.intrusionDetectionEnabled());
   a.setFireDetectionEnabled(b.fireDetectionEnabled());a.setNotificationEnabled(b.notificationEnabled());a.setUpdatedAt(now());
   return AwayView.of(away.save(a));
 }
 public Map<String,SensorCatalog.Metric> metrics(Long id,Long hid) {
   access.lock(hid);access.member(id,hid);return Map.copyOf(catalog.getMetrics());
 }
 public List<ThresholdView> thresholds(Long id,Long hid) {
   access.lock(hid);access.member(id,hid);return thresholds.findByHouseHouseIdOrderByMetric(hid).stream()
       .filter(threshold -> catalog.getMetrics().containsKey(threshold.getMetric()))
       .map(ThresholdView::of).toList();
 }
 public ThresholdView threshold(Long id,Long hid,String metric,ThresholdWrite b) {
   var h=access.lock(hid);access.owner(id,hid);
   if(!metric.matches("[A-Z][A-Z0-9_]{0,63}")) throw error(400,"INVALID_REQUEST","Tên chỉ số không hợp lệ.");
   var c=catalog.require(metric);
   if(!c.unit().equals(b.unit())||b.warningThreshold().compareTo(b.criticalThreshold())>=0||
     b.warningThreshold().compareTo(c.minimum())<0||b.criticalThreshold().compareTo(c.maximum())>0)
     throw error(400,"INVALID_SENSOR_THRESHOLD","Ngưỡng/đơn vị không phù hợp thông số cảm biến.");
   var t=thresholds.findByHouseHouseIdAndMetric(hid,metric).orElseGet(()->{
     var v=new SensorThreshold();v.setHouse(h);v.setMetric(metric);v.setCreatedAt(now());return v;
   });
   var hysteresis = b.hysteresis() == null ? t.getHysteresisValue() : b.hysteresis();
   boolean ppm = "LPG_PPM".equals(metric) || "AIR_QUALITY_PPM".equals(metric);
   if (b.hysteresis() != null && (!ppm || hysteresis.signum() < 0)
       || ppm && hysteresis != null && hysteresis.compareTo(b.warningThreshold().subtract(c.minimum())) > 0) {
     throw error(400,"INVALID_SENSOR_THRESHOLD","Độ chênh hồi phục không phù hợp với ngưỡng cảm biến.");
   }
   boolean changed = !Objects.equals(t.getEnabled(), b.enabled()) || !Objects.equals(t.getUnit(), b.unit())
     || t.getWarningValue() == null || t.getWarningValue().compareTo(b.warningThreshold()) != 0
     || t.getCriticalValue() == null || t.getCriticalValue().compareTo(b.criticalThreshold()) != 0
     || b.hysteresis() != null && (t.getHysteresisValue() == null || t.getHysteresisValue().compareTo(hysteresis) != 0);
   if (changed) environmentEpisodes.resetPendingForThresholdChange(hid, metric);
   t.setSensorType(c.sensorType());t.setMinValue(c.minimum());t.setMaxValue(c.maximum());t.setUnit(b.unit());
   t.setWarningValue(b.warningThreshold());t.setCriticalValue(b.criticalThreshold());t.setEnabled(b.enabled());t.setUpdatedAt(now());
   t.setHysteresisValue(hysteresis);
   return ThresholdView.of(thresholds.saveAndFlush(t));
 }
}
