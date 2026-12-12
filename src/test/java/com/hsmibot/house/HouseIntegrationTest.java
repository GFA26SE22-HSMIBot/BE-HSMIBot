package com.hsmibot.house;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.*;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.service.*;
import com.hsmibot.house.config.SensorCatalog;
import com.hsmibot.house.dto.HouseDtos.*;
import com.hsmibot.face.service.*;
import com.hsmibot.face.entity.*;
import com.hsmibot.face.repository.*;
import com.hsmibot.face.dto.FaceDtos.*;
import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.io.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")
class HouseIntegrationTest {
 @Autowired HouseService houses; @Autowired InvitationService invitations; @Autowired FaceService faces;
 @Autowired HousePolicyService policies;
 @Autowired AccountRepository accounts; @Autowired HouseRepository houseRepo; @MockitoSpyBean HouseMemberRepository members;
 @Autowired HouseInvitationRepository inviteRepo; @Autowired FaceProfileRepository profiles; @MockitoSpyBean FaceImageRepository images;
 @MockitoSpyBean PrivateFaceStorage storage; @Autowired SensorCatalog catalog;
 @MockitoSpyBean com.hsmibot.robot.service.TeleopService teleop;
 @Autowired MockMvc mvc; @Autowired JwtService jwt; @Autowired JsonMapper json;
 @Autowired PlatformTransactionManager manager;
 @MockitoBean EmailService mail;
 static final Path STORAGE=createTemp();
 static Path createTemp(){try{return Files.createTempDirectory("hsmibot-face-test-").toRealPath();}catch(IOException e){throw new UncheckedIOException(e);}}
 @DynamicPropertySource static void properties(DynamicPropertyRegistry p) {
   p.add("app.face.storage-root",()->STORAGE.toString());p.add("app.face.cleanup-enabled",()->false);
 }
 Long owner,member,outsider,hid,mid;
 @BeforeEach void setup() {
   owner=account();member=account();outsider=account();
   hid=houses.create(owner,new HouseWrite("Nhà test",null,null)).house().houseId();
   mid=houses.add(owner,hid,new MemberWrite("Người thân")).houseMemberId();
 }
 Long account() {
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Test User");
   a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());a.setPasswordHash("fixture");
   a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));a.setUpdatedAt(a.getCreatedAt());return accounts.saveAndFlush(a).getAccountId();
 }
 String email(Long id){return accounts.findById(id).orElseThrow().getEmail();}
 InviteWrite inviteBody(Long target){return new InviteWrite(email(member),target);}
 void join() {invitations.accept(member,invitations.create(owner,hid,inviteBody(mid)).invitationId());}
 MockMultipartFile png() throws IOException {
   var out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB),"png",out);
   return new MockMultipartFile("file","../fake.jpg","text/plain",out.toByteArray());
 }
 void forbidden(Runnable action,String code) {
   assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));
 }
 @Test void createMembershipAndConfigurationAndMultipleHouses() {
   var detail=houses.get(owner,hid);
   assertThat(detail.membership().role()).isEqualTo(MemberRole.OWNER);
   assertThat(houses.away(owner,hid).configuration().enabled()).isFalse();
   houses.create(owner,new HouseWrite("Nhà thứ hai",null,null));
   assertThat(houses.mine(owner,0,100).totalElements()).isEqualTo(2);
   assertThat(houses.member(owner,hid,mid).accountId()).isNull();
 }
 @Test void outsiderAndMemberCannotEscalateOrAccessOtherHouse() {
   forbidden(()->houses.get(outsider,hid),"HOUSE_ACCESS_DENIED");join();
   forbidden(()->houses.update(member,hid,new HouseWrite("Hack",null,null)),"HOUSE_OWNER_REQUIRED");
   forbidden(()->houses.add(member,hid,new MemberWrite("Hack")),"HOUSE_OWNER_REQUIRED");
   var other=houses.create(outsider,new HouseWrite("Khác",null,null)).house().houseId();
   forbidden(()->houses.get(owner,other),"HOUSE_ACCESS_DENIED");
   forbidden(()->houses.member(owner,hid,houses.get(outsider,other).membership().houseMemberId()),"HOUSE_MEMBER_NOT_FOUND");
 }
 @Test void ownerCannotLeaveOrBeRemovedAndAccountIsNeverRoleAuthority() {
   forbidden(()->houses.leave(owner,hid),"HOUSE_OWNER_PROTECTED");
   forbidden(()->houses.remove(owner,hid,houses.get(owner,hid).membership().houseMemberId()),"HOUSE_OWNER_PROTECTED");
 }
 @Test void invitationLinksExactExistingMemberAndKeepsFace() throws Exception {
   var face=faces.create(owner,hid,mid);var image=faces.upload(owner,hid,mid,png());
   var invite=invitations.create(owner,hid,inviteBody(mid));
   assertThat(invite.emailDeliveryStatus()).isEqualTo(DeliveryStatus.SENT);
   var accepted=invitations.accept(member,invite.invitationId());
   assertThat(accepted.membership().houseMemberId()).isEqualTo(mid);
   assertThat(accepted.membership().accountId()).isEqualTo(member);
   assertThat(faces.get(member,hid,mid).faceProfileId()).isEqualTo(face.faceProfileId());
   assertThat(faces.get(member,hid,mid).images().getFirst().imageId()).isEqualTo(image.imageId());
   forbidden(()->invitations.accept(member,invite.invitationId()),"INVITATION_NOT_PENDING");
 }
 @Test void acceptingInvitationConfirmsRolePerHouseAndKeepsOwnerControlledViewPermissions() throws Exception {
   var owned = houses.create(member,new HouseWrite("Nhà của thành viên",null,null));
   var invite = invitations.create(owner,hid,inviteBody(null));
   String memberToken = "Bearer "+jwt.issue(member);

   mvc.perform(post("/api/houses/invitations/"+invite.invitationId()+"/accept").header("Authorization",memberToken))
     .andExpect(status().isOk())
     .andExpect(jsonPath("$.data.invitation.status").value("ACCEPTED"))
     .andExpect(jsonPath("$.data.membership.role").value("MEMBER"))
     .andExpect(jsonPath("$.data.membership.status").value("ACTIVE"));
   mvc.perform(get("/api/houses/"+hid).header("Authorization",memberToken))
     .andExpect(status().isOk()).andExpect(jsonPath("$.data.membership.role").value("MEMBER"));
   assertThat(houses.get(member,owned.house().houseId()).membership().role()).isEqualTo(MemberRole.OWNER);

   mvc.perform(get("/api/houses/"+hid+"/access-policy").header("Authorization",memberToken))
     .andExpect(status().isOk())
     .andExpect(jsonPath("$.data.memberLiveViewEnabled").value(false))
     .andExpect(jsonPath("$.data.memberHistoryEnabled").value(false))
     .andExpect(jsonPath("$.data.memberMediaEnabled").value(false));
   for (var permission : HousePolicyService.Permission.values()) {
     forbidden(()->policies.require(member,hid,permission),"HOUSE_POLICY_DENIED");
     policies.require(owner,hid,permission);
   }

   policies.update(owner,hid,new HousePolicyService.Policy(false,true,false,policies.get(owner,hid).revision()));
   policies.require(member,hid,HousePolicyService.Permission.HISTORY);
   forbidden(()->policies.require(member,hid,HousePolicyService.Permission.LIVE_VIEW),"HOUSE_POLICY_DENIED");
   forbidden(()->policies.require(member,hid,HousePolicyService.Permission.MEDIA),"HOUSE_POLICY_DENIED");
 }
 @Test void invitationsRejectWrongEmailDuplicateExpiryAndRevoke() {
   var invite=invitations.create(owner,hid,inviteBody(null));
   forbidden(()->invitations.accept(outsider,invite.invitationId()),"INVITATION_EMAIL_MISMATCH");
   forbidden(()->invitations.create(owner,hid,inviteBody(null)),"INVITATION_ALREADY_PENDING");
   invitations.reject(member,invite.invitationId());
   forbidden(()->invitations.accept(member,invite.invitationId()),"INVITATION_NOT_PENDING");
   var second=invitations.create(owner,hid,inviteBody(null));invitations.revoke(owner,hid,second.invitationId());
   forbidden(()->invitations.accept(member,second.invitationId()),"INVITATION_NOT_PENDING");
   var third=invitations.create(owner,hid,inviteBody(null));var row=inviteRepo.findById(third.invitationId()).orElseThrow();
   row.setExpiresAt(Instant.now().minusSeconds(1));inviteRepo.saveAndFlush(row);
   forbidden(()->invitations.accept(member,third.invitationId()),"INVITATION_EXPIRED");
   assertThat(invitations.mine(member,InvitationStatus.EXPIRED,0,20).items()).hasSize(1);
 }
 @Test void smtpFailurePreservesInvitationAndResendDoesNotExtendExpiry() {
   doThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"EMAIL_SERVICE_UNAVAILABLE","SMTP unavailable"))
     .when(mail).sendHouseInvitation(anyString(),anyLong(),anyString());
   var invite=invitations.create(owner,hid,inviteBody(null));
   assertThat(invite.emailDeliveryStatus()).isEqualTo(DeliveryStatus.FAILED);
   assertThat(invite.status()).isEqualTo(InvitationStatus.PENDING);
   forbidden(()->invitations.send(owner,hid,invite.invitationId()),"INVITATION_RATE_LIMITED");
   var row=inviteRepo.findById(invite.invitationId()).orElseThrow();row.setLastEmailAttemptAt(Instant.now().minusSeconds(61));inviteRepo.saveAndFlush(row);
   doNothing().when(mail).sendHouseInvitation(anyString(),anyLong(),anyString());
   var resent=invitations.send(owner,hid,invite.invitationId());
   assertThat(resent.emailDeliveryStatus()).isEqualTo(DeliveryStatus.SENT);
   assertThat(resent.expiresAt()).isEqualTo(invite.expiresAt());
 }
 @Test void leaveAndRejoinReuseMembershipButOnlyOwnerCanReactivateFace() throws Exception {
   join();faces.create(member,hid,mid);faces.upload(member,hid,mid,png());
   faces.status(member,hid,mid,new StatusWrite("ACTIVE"));houses.leave(member,hid);
   verify(teleop).accessRevoked(member,hid);
   assertThat(faces.get(owner,hid,mid).status()).isEqualTo(FaceStatus.INACTIVE);
   forbidden(()->houses.get(member,hid),"HOUSE_ACCESS_DENIED");
   var accepted=invitations.accept(member,invitations.create(owner,hid,inviteBody(null)).invitationId());
   assertThat(accepted.membership().houseMemberId()).isEqualTo(mid);
   forbidden(()->faces.status(member,hid,mid,new StatusWrite("ACTIVE")),"FACE_PROFILE_ACTIVATION_REQUIRED");
   assertThat(faces.status(owner,hid,mid,new StatusWrite("ACTIVE")).requiresOwnerActivation()).isFalse();
 }
 @Test void memberOnlyOwnFaceAndImagesStayPrivate() throws Exception {
   faces.create(owner,hid,mid);var uploaded=faces.upload(owner,hid,mid,png());join();
   var other=houses.add(owner,hid,new MemberWrite("Bé")).houseMemberId();faces.create(owner,hid,other);
   forbidden(()->faces.get(member,hid,other),"FACE_PROFILE_ACCESS_DENIED");
   forbidden(()->faces.download(owner,hid,other,uploaded.imageId()),"FACE_IMAGE_NOT_FOUND");
   assertThat(faces.download(member,hid,mid,uploaded.imageId()).contentType()).isEqualTo("image/png");
   mvc.perform(get("/api/houses/"+hid+"/members/"+mid+"/face-profile/images/"+uploaded.imageId())
     .header("Authorization","Bearer "+jwt.issue(member))).andExpect(status().isOk())
     .andExpect(header().string("Cache-Control","no-store")).andExpect(content().contentType("image/png"));
   var response=mvc.perform(get("/api/houses/"+hid+"/members/"+mid+"/face-profile")
     .header("Authorization","Bearer "+jwt.issue(member))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
   assertThat(response).doesNotContain("storageKey","embedding","imageUrl");
 }
 @Test void uploadValidatesBytesLimitCountAndActivation() throws Exception {
   faces.create(owner,hid,mid);
   forbidden(()->faces.status(owner,hid,mid,new StatusWrite("ACTIVE")),"FACE_PROFILE_HAS_NO_IMAGES");
   forbidden(()->faces.upload(owner,hid,mid,new MockMultipartFile("file","x.png","image/png","not-image".getBytes())),"UNSUPPORTED_IMAGE_TYPE");
   forbidden(()->faces.upload(owner,hid,mid,new MockMultipartFile("file","x.png","image/png",new byte[5_242_881])),"FILE_TOO_LARGE");
   for(int i=0;i<5;i++)faces.upload(owner,hid,mid,png());
   var extra=png();forbidden(()->faces.upload(owner,hid,mid,extra),"FACE_IMAGE_LIMIT_EXCEEDED");
   assertThat(faces.status(owner,hid,mid,new StatusWrite("ACTIVE")).status()).isEqualTo(FaceStatus.ACTIVE);
 }
 @Test void deletingLastImageHidesItAndRemovesFileAndMetadata() throws Exception {
   faces.create(owner,hid,mid);var image=faces.upload(owner,hid,mid,png());
   String key=images.findById(image.imageId()).orElseThrow().getStorageKey();
   faces.status(owner,hid,mid,new StatusWrite("ACTIVE"));faces.delete(owner,hid,mid,image.imageId());
   forbidden(()->faces.download(owner,hid,mid,image.imageId()),"FACE_IMAGE_NOT_FOUND");
   assertThat(faces.get(owner,hid,mid).status()).isEqualTo(FaceStatus.INACTIVE);
   assertThat(images.findById(image.imageId())).isEmpty();assertThat(STORAGE.resolve(key)).doesNotExist();
 }
 @Test void removingMemberRevokesTargetInvitationAndDisablesFace() {
   faces.create(owner,hid,mid);var invite=invitations.create(owner,hid,inviteBody(mid));
   houses.remove(owner,hid,mid);
   assertThat(faces.get(owner,hid,mid).requiresOwnerActivation()).isTrue();
   forbidden(()->invitations.accept(member,invite.invitationId()),"INVITATION_NOT_PENDING");
 }
 @Test void awayAndThresholdRulesAndEmptyHardwareCatalog() {
   forbidden(()->houses.away(owner,hid,new AwayWrite(true,LocalTime.NOON,null,"Asia/Ho_Chi_Minh",false,false,false,false)),"INVALID_TIME_RANGE");
   var updated=houses.away(owner,hid,new AwayWrite(true,LocalTime.of(22,0),LocalTime.of(6,0),"Asia/Ho_Chi_Minh",false,true,false,true));
   assertThat(updated.configuration().startTime()).isEqualTo(LocalTime.of(22,0));
   var previous=new java.util.LinkedHashMap<>(catalog.getMetrics());
   var b=new ThresholdWrite(BigDecimal.valueOf(45),BigDecimal.valueOf(60),"CELSIUS",true);
   catalog.setMetrics(Map.of());
   try {
     forbidden(()->houses.threshold(owner,hid,"SMOKE",b),"SENSOR_METRIC_NOT_CONFIGURED");
     catalog.setMetrics(Map.of("TEST_TEMP",new SensorCatalog.Metric("CELSIUS","test-fixture",BigDecimal.ZERO,BigDecimal.valueOf(100))));
     assertThat(houses.threshold(owner,hid,"TEST_TEMP",b).configuration().criticalThreshold()).isEqualByComparingTo("60");
     forbidden(()->houses.threshold(owner,hid,"TEST_TEMP",new ThresholdWrite(BigDecimal.valueOf(60),BigDecimal.valueOf(45),"CELSIUS",true)),"INVALID_SENSOR_THRESHOLD");
   } finally {catalog.setMetrics(previous);}
 }
 @Test void concurrentAcceptOnlySucceedsOnce() throws Exception {
   var invite=invitations.create(owner,hid,inviteBody(null));var gate=new CountDownLatch(1);
   try(var executor=Executors.newFixedThreadPool(2)) {
     Callable<Boolean> action=()->{gate.await();try{invitations.accept(member,invite.invitationId());return true;}catch(ApiException e){return false;}};
     var a=executor.submit(action);var b=executor.submit(action);gate.countDown();
     assertThat(List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
   }
 }
 @Test void simultaneousUploadsDoNotExceedFive() throws Exception {
   faces.create(owner,hid,mid);for(int i=0;i<4;i++)faces.upload(owner,hid,mid,png());
   var first=png();var second=png();var gate=new CountDownLatch(1);
   try(var executor=Executors.newFixedThreadPool(2)) {
     var a=executor.submit(()->{gate.await();try{faces.upload(owner,hid,mid,first);return true;}catch(ApiException e){return false;}});
     var b=executor.submit(()->{gate.await();try{faces.upload(owner,hid,mid,second);return true;}catch(ApiException e){return false;}});
     gate.countDown();assertThat(List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
   }
   assertThat(faces.get(owner,hid,mid).images()).hasSize(5);
 }
 @Test void httpValidationAndSecurityAndMultipartContract() throws Exception {
   mvc.perform(get("/api/houses")).andExpect(status().isUnauthorized());
   mvc.perform(post("/api/houses").header("Authorization","Bearer "+jwt.issue(owner))
     .contentType("application/json").content("{\"houseName\":\" \"}")).andExpect(status().isBadRequest());
   mvc.perform(get("/api/houses").header("Authorization","Bearer "+jwt.issue(owner)).param("size","101")).andExpect(status().isBadRequest());
   faces.create(owner,hid,mid);
   mvc.perform(multipart("/api/houses/"+hid+"/members/"+mid+"/face-profile/images").file(png())
     .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isCreated());
 }
 @Test void membershipFailureRollsBackNewHouse() {
   long count=houseRepo.count();
   doThrow(new IllegalStateException("test rollback")).when(members).saveAndFlush(any(HouseMember.class));
   assertThatThrownBy(()->houses.create(owner,new HouseWrite("Rollback",null,null))).isInstanceOf(IllegalStateException.class);
   assertThat(houseRepo.count()).isEqualTo(count);
 }
 @Test void metadataFailureRollsBackAndRemovesWrittenFile() throws Exception {
   faces.create(owner,hid,mid);
   long count;
   try(var files=Files.list(STORAGE)){count=files.count();}
   doThrow(new org.springframework.dao.DataIntegrityViolationException("test metadata failure"))
     .when(images).saveAndFlush(any(FaceImage.class));
   var upload=png();
   assertThatThrownBy(()->faces.upload(owner,hid,mid,upload)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
   assertThat(faces.get(owner,hid,mid).images()).isEmpty();
   try(var files=Files.list(STORAGE)){assertThat(files.count()).isEqualTo(count);}
 }
 @Test void deletionFailureCanBeRetriedWithoutRestoringAccess() throws Exception {
   faces.create(owner,hid,mid);var image=faces.upload(owner,hid,mid,png());
   String key=images.findById(image.imageId()).orElseThrow().getStorageKey();
   doThrow(new IOException("test unavailable storage")).when(storage).delete(key);
   forbidden(()->faces.delete(owner,hid,mid,image.imageId()),"FACE_STORAGE_UNAVAILABLE");
   assertThat(STORAGE.resolve(key)).exists();
   forbidden(()->faces.download(owner,hid,mid,image.imageId()),"FACE_IMAGE_NOT_FOUND");
   doCallRealMethod().when(storage).delete(key);faces.delete(owner,hid,mid,image.imageId());
   assertThat(images.findById(image.imageId())).isEmpty();assertThat(STORAGE.resolve(key)).doesNotExist();
 }
 @Test void accountInactiveCannotUseHouseEndpoints() throws Exception {
   var a=accounts.findById(owner).orElseThrow();a.deactivate();accounts.saveAndFlush(a);
   mvc.perform(get("/api/houses/"+hid).header("Authorization","Bearer "+jwt.issue(owner)))
     .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
 }
 @AfterAll static void cleanupFiles() throws IOException {
   if(Files.exists(STORAGE))try(var paths=Files.walk(STORAGE)) {
     for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
   }
 }
}
