package com.hsmibot.face.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.face.entity.*;
import com.hsmibot.face.dto.FaceDtos.*;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.repository.*;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.service.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.time.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class FaceService {
 private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(FaceService.class);
 private final HouseAccess access;private final FaceProfileRepository profiles;
 private final FaceImageRepository images;
 private final PrivateFaceStorage storage;private final FaceEmbeddingRepository embeddings;
 private final FaceAiClient ai;private final Clock clock;private final TransactionTemplate tx;
 public FaceService(HouseAccess access,FaceProfileRepository profiles,FaceImageRepository images,
   PrivateFaceStorage storage,FaceEmbeddingRepository embeddings,FaceAiClient ai,Clock clock,PlatformTransactionManager manager) {
   this.access=access;this.profiles=profiles;this.images=images;this.storage=storage;this.embeddings=embeddings;
   this.ai=ai;this.clock=clock;
   tx=new TransactionTemplate(manager);
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private FaceProfile profile(Long mid) {
   return profiles.findByHouseMemberHouseMemberId(mid).orElseThrow(()->error(404,"FACE_PROFILE_NOT_FOUND","Chưa có hồ sơ khuôn mặt."));
 }
 private ProfileView view(FaceProfile p) {
   return new ProfileView(p.getFaceProfileId(),p.getHouseMember().getHouseMemberId(),p.getStatus(),
     p.isRequiresOwnerActivation(),images.findByProfileFaceProfileIdAndStatusOrderByImageId(p.getFaceProfileId(),ImageStatus.AVAILABLE).stream().map(ImageView::of).toList());
 }
 @Transactional public ProfileView create(Long id,Long hid,Long mid) {
   access.lock(hid);access.face(id,hid,mid);var m=access.target(hid,mid);HouseService.active(m);
   if(profiles.findByHouseMemberHouseMemberId(mid).isPresent())throw error(409,"FACE_PROFILE_ALREADY_EXISTS","Đã có profile cho thành viên.");
   var p=new FaceProfile();p.setHouseMember(m);p.setStatus(FaceStatus.PENDING);p.setCreatedAt(now());p.setUpdatedAt(now());
   return view(profiles.saveAndFlush(p));
 }
 @Transactional public ProfileView get(Long id,Long hid,Long mid) {
   access.lock(hid);access.face(id,hid,mid);return view(profile(mid));
 }
 @Transactional public ProfileView status(Long id,Long hid,Long mid,StatusWrite body) {
   access.lock(hid);var caller=access.face(id,hid,mid);var p=profile(mid);var desired=FaceStatus.valueOf(body.status());
   if(desired==FaceStatus.ACTIVE) {
     HouseService.active(access.target(hid,mid));
     if(p.isRequiresOwnerActivation()&&caller.getRole()!=MemberRole.OWNER)
       throw error(409,"FACE_PROFILE_ACTIVATION_REQUIRED","Cần OWNER xác nhận kích hoạt lại.");
     if(images.countByProfileFaceProfileIdAndStatus(p.getFaceProfileId(),ImageStatus.AVAILABLE)==0)
       throw error(409,"FACE_PROFILE_HAS_NO_IMAGES","Cần ít nhất một ảnh hợp lệ.");
     p.setRequiresOwnerActivation(false);
   }
   p.setStatus(desired);p.setUpdatedAt(now());profiles.save(p);return view(p);
 }
 public ImageView upload(Long id,Long hid,Long mid,MultipartFile file) {
   tx.executeWithoutResult(s->{access.lock(hid);access.face(id,hid,mid);HouseService.active(access.target(hid,mid));profile(mid);});
   var prepared=storage.prepare(file);var key=new AtomicReference<String>();
   try {
     return tx.execute(s->{
       access.lock(hid);access.face(id,hid,mid);HouseService.active(access.target(hid,mid));var p=profile(mid);
       if(images.countByProfileFaceProfileIdAndStatus(p.getFaceProfileId(),ImageStatus.AVAILABLE)>=5)
         throw error(409,"FACE_IMAGE_LIMIT_EXCEEDED","Mỗi profile tối đa 5 ảnh.");
       key.set(storage.write(prepared,hid,mid,p.getFaceProfileId()));
       var i=new FaceImage();i.setProfile(p);i.setStorageKey(key.get());i.setContentType(prepared.contentType());
       i.setSizeBytes(prepared.bytes().length);i.setWidth(prepared.width());i.setHeight(prepared.height());
       i.setStatus(ImageStatus.AVAILABLE);i.setUploadedBy(access.account(id));i.setCreatedAt(now());i.setUpdatedAt(now());
       return ImageView.of(images.saveAndFlush(i));
     });
   } catch(RuntimeException failure) {
     if(key.get()!=null) {
       try {storage.delete(key.get());} catch(IOException io) {
         failure.addSuppressed(io);
       }
     }
     throw failure;
   }
 }
 /** Replaces the profile gallery with five photos that passed detection, pose and identity checks. */
 public ProfileView enroll(Long id, Long hid, Long mid, List<MultipartFile> slots) {
   if (slots == null || slots.size() != 5) throw error(400, "FACE_ENROLLMENT_COUNT", "Cần đúng 5 ảnh.");
   var prepared = new ArrayList<PrivateFaceStorage.Prepared>();
   for (int i = 0; i < slots.size(); i++) {
     try {
       prepared.add(storage.prepare(slots.get(i)));
     } catch (ApiException failure) {
       throw error(failure.status().value(), failure.code(), "Ảnh " + (i + 1) + ": " + failure.getMessage());
     }
   }
   long profileId = tx.execute(status -> {
     access.lock(hid); access.face(id, hid, mid); HouseService.active(access.target(hid, mid));
     return profile(mid).getFaceProfileId();
   });
   FaceAiClient.Enrollment enrollment;
   try {
     enrollment = ai.enroll(prepared.stream().map(PrivateFaceStorage.Prepared::bytes).toList());
   } catch (FaceAiClient.RejectedException rejected) {
     throw error(400, rejected.code(), rejected.getMessage());
   } catch (FaceAiClient.UnavailableException down) {
     throw error(503, "FACE_AI_UNAVAILABLE", "Chưa kiểm tra được khuôn mặt. Hãy thử lại.");
   }
   var keys = new ArrayList<String>();
   var retired = new ArrayList<String>();
   ProfileView saved;
   try {
     for (var image : prepared) keys.add(storage.write(image, hid, mid, profileId));
     saved = tx.execute(status -> {
       access.lock(hid); access.face(id, hid, mid); HouseService.active(access.target(hid, mid));
       var p = profile(mid);
       if (!p.getFaceProfileId().equals(profileId)) throw error(409, "DATA_CONFLICT", "Hồ sơ khuôn mặt đã thay đổi.");
       var old = images.findByProfileFaceProfileId(profileId);
       old.forEach(image -> retired.add(image.getStorageKey()));
       images.deleteAll(old);
       images.flush();
       var stored = new ArrayList<FaceImage>();
       for (int i = 0; i < prepared.size(); i++) {
         var image = new FaceImage();
         var file = prepared.get(i);
         image.setProfile(p); image.setStorageKey(keys.get(i)); image.setContentType(file.contentType());
         image.setSizeBytes(file.bytes().length); image.setWidth(file.width()); image.setHeight(file.height());
         image.setStatus(ImageStatus.AVAILABLE); image.setUploadedBy(access.account(id));
         image.setCreatedAt(now()); image.setUpdatedAt(now());
         stored.add(images.save(image));
       }
       images.flush();
       for (int i = 0; i < stored.size(); i++) {
         var row = new FaceEmbedding();
         row.setFaceImageId(stored.get(i).getImageId());
         row.setModelFingerprint(enrollment.fingerprint());
         row.setStatus("READY");
         row.setVector(FaceAiClient.encode(enrollment.embeddings().get(i)));
         row.setCreatedAt(now());
         embeddings.save(row);
       }
       p.setUpdatedAt(now());
       return view(p);
     });
   } catch (RuntimeException failure) {
     for (String key : keys) {
       try { storage.delete(key); } catch (IOException | RuntimeException cleanupFailure) {
         failure.addSuppressed(cleanupFailure);
       }
     }
     throw failure;
   }
   // The new rows/files are committed. Retired-file cleanup can no longer
   // enter the rollback path or remove the newly registered originals.
   for (String key : retired) {
     try { storage.delete(key); } catch (IOException | RuntimeException cleanupFailure) {
       log.warn("Retired face image cleanup deferred; kind={}",cleanupFailure.getClass().getSimpleName());
     }
   }
   return saved;
 }
 private FaceImage image(FaceProfile p,Long iid) {
   if(iid==null||iid<=0)throw error(400,"INVALID_REQUEST","ID phải là số dương.");
   return images.findByProfileFaceProfileIdAndImageId(p.getFaceProfileId(),iid)
     .orElseThrow(()->error(404,"FACE_IMAGE_NOT_FOUND","Không tìm thấy ảnh trong profile."));
 }
 public record Download(byte[] bytes,String contentType) {}
 @Transactional public Download download(Long id,Long hid,Long mid,Long iid) {
   access.lock(hid);access.face(id,hid,mid);var i=image(profile(mid),iid);
   if(i.getStatus()!=ImageStatus.AVAILABLE)throw error(404,"FACE_IMAGE_NOT_FOUND","Ảnh đã bị xóa.");
   return new Download(storage.read(i.getStorageKey()),i.getContentType());
 }
 public DeleteView delete(Long id,Long hid,Long mid,Long iid) {
   String key=tx.execute(status->{access.lock(hid);access.face(id,hid,mid);var p=profile(mid);var i=image(p,iid);
     i.setStatus(ImageStatus.DELETING);i.setUpdatedAt(now());images.saveAndFlush(i);
     if(images.countByProfileFaceProfileIdAndStatus(p.getFaceProfileId(),ImageStatus.AVAILABLE)==0){p.setStatus(FaceStatus.INACTIVE);p.setUpdatedAt(now());}
     return i.getStorageKey();});
   try{storage.delete(key);}catch(IOException e){throw error(503,"FACE_STORAGE_UNAVAILABLE","Xóa file chưa thành công; ảnh đã ẩn, hãy thử lại cùng yêu cầu.");}
   tx.executeWithoutResult(status->{access.lock(hid);access.face(id,hid,mid);images.delete(image(profile(mid),iid));});
   return new DeleteView(iid,"DELETED");
 }
}
