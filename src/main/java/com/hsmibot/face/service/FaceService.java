package com.hsmibot.face.service;

import com.hsmibot.face.entity.*;
import com.hsmibot.face.dto.FaceDtos.*;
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
import java.util.concurrent.atomic.AtomicReference;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class FaceService {
 private final HouseAccess access;private final FaceProfileRepository profiles;
 private final FaceImageRepository images;
 private final PrivateFaceStorage storage;private final Clock clock;private final TransactionTemplate tx;
 public FaceService(HouseAccess access,FaceProfileRepository profiles,FaceImageRepository images,
   PrivateFaceStorage storage,Clock clock,PlatformTransactionManager manager) {
   this.access=access;this.profiles=profiles;this.images=images;this.storage=storage;this.clock=clock;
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
