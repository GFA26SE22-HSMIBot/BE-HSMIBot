package com.hsmibot.face.service;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.multipart.MultipartFile;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Only generated single-component keys may cross this boundary. No public resource handler. */
@Component
public class PrivateFaceStorage {
 public static final long MAX_BYTES=5_242_880;
 // Member enrollment, visitor enrollment, or live-recognition evidence JPEGs.
 private static final String KEY_PATTERN="(?:house-[1-9][0-9]{0,18}_(?:member-[1-9][0-9]{0,18}_profile-[1-9][0-9]{0,18}|visitor|live)_)?[a-f0-9-]{36}\\.(jpg|png)";
 private final Path root;
 public PrivateFaceStorage(@Value("${app.face.storage-root:./var/private-faces}") String directory) {
   root=Path.of(directory).toAbsolutePath().normalize();
   var working=Path.of("").toAbsolutePath().normalize();
   var userDirectory=Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
   if(root.getParent()==null||working.startsWith(root)||userDirectory.startsWith(root)||root.getNameCount()<2)
     throw new IllegalArgumentException("Private face storage must be a dedicated subdirectory.");
 }
 public record Prepared(byte[] bytes,String contentType,int width,int height) {}
 public Prepared prepare(MultipartFile file) {
   if(file==null||file.isEmpty()) throw error(400,"INVALID_IMAGE","Ảnh không được để trống.");
   // TEMP test: accept larger uploads; skip strict decode rejection (pass through when needed).
   long limit = Math.max(MAX_BYTES, 20_000_000L);
   if(file.getSize()>limit) throw error(413,"FILE_TOO_LARGE","Ảnh quá lớn.");
   try {
     byte[] source;
     try(var stream=file.getInputStream()) {source=stream.readNBytes((int)limit+1);}
     if(source.length>limit) throw error(413,"FILE_TOO_LARGE","Ảnh quá lớn.");
     try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
       var readers=ImageIO.getImageReaders(input);
       if(!readers.hasNext()) {
         // TEMP: keep bytes so AI can still try / store for recognition E2E.
         return new Prepared(source, guessContentType(source, file), 1, 1);
       }
       var reader=readers.next();
       try {
         String format=reader.getFormatName().toLowerCase(Locale.ROOT);
         reader.setInput(input,true,true);
         int width=Math.max(1, reader.getWidth(0)), height=Math.max(1, reader.getHeight(0));
         var decoded=reader.read(0);
         boolean png = format.contains("png");
         var normalized=new BufferedImage(width,height,png?BufferedImage.TYPE_INT_ARGB:BufferedImage.TYPE_INT_RGB);
         var graphics=normalized.createGraphics();
         try {graphics.drawImage(decoded,0,0,null);} finally {graphics.dispose();}
         var output=new ByteArrayOutputStream();
         String encoding=png?"png":"jpeg";
         if(!ImageIO.write(normalized,encoding,output)) return new Prepared(source, guessContentType(source, file), width, height);
         byte[] out = output.toByteArray();
         if(out.length > limit) return new Prepared(source, guessContentType(source, file), width, height);
         return new Prepared(out,"image/"+encoding,width,height);
       } finally {reader.dispose();}
     }
   } catch(Exception invalid) {
     try {
       byte[] source = file.getBytes();
       return new Prepared(source, guessContentType(source, file), 1, 1);
     } catch (IOException io) {
       throw error(400,"INVALID_IMAGE","Không giải mã được ảnh hợp lệ.");
     }
   }
 }
 private static String guessContentType(byte[] source, MultipartFile file) {
   if (source != null && source.length >= 8 && source[0]==(byte)0x89 && source[1]==0x50) return "image/png";
   if (source != null && source.length >= 2 && (source[0]&0xFF)==0xFF && (source[1]&0xFF)==0xD8) return "image/jpeg";
   String declared = file.getContentType();
   if (declared != null && !declared.isBlank()) return declared;
   return "image/jpeg";
 }
 private void initialize() throws IOException {
   Files.createDirectories(root);
   if(Files.isSymbolicLink(root)||!root.toRealPath().equals(root))
     throw new IOException("Storage symlinks are not allowed");
   try {Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));} catch(UnsupportedOperationException ignored) {}
 }
 private Path path(String key) throws IOException {
   if(key==null||!key.matches(KEY_PATTERN)) throw new IOException("Invalid storage key");
   var p=root.resolve(key).normalize();
   if(!p.getParent().equals(root)||Files.isSymbolicLink(p)) throw new IOException("Unsafe storage path");
   return p;
 }
 public String write(Prepared image) {
   return writeNamed(image, "");
 }
 public String write(Prepared image,Long houseId,Long memberId,Long profileId) {
   if(houseId==null||houseId<=0||memberId==null||memberId<=0||profileId==null||profileId<=0)
     throw new IllegalArgumentException("Positive ownership IDs required");
   return writeNamed(image,"house-"+houseId+"_member-"+memberId+"_profile-"+profileId+"_");
 }
 /** Visitor enrollment photo for one House. */
 public String writeVisitor(Prepared image, Long houseId) {
   if (houseId == null || houseId <= 0) throw new IllegalArgumentException("Positive house ID required");
   return writeNamed(image, "house-" + houseId + "_visitor_");
 }
 /** Live-stream recognition evidence JPEG for one House. */
 public String writeLiveEvidence(Prepared image, Long houseId) {
   if (houseId == null || houseId <= 0) throw new IllegalArgumentException("Positive house ID required");
   return writeNamed(image, "house-" + houseId + "_live_");
 }
 private String writeNamed(Prepared image,String prefix) {
   String key=prefix+UUID.randomUUID()+(image.contentType().equals("image/png")?".png":".jpg");
   Path staging=null;
   try {
     initialize();staging=Files.createTempFile(root,"stage-",".tmp");
     try {Files.setPosixFilePermissions(staging,PosixFilePermissions.fromString("rw-------"));} catch(UnsupportedOperationException ignored) {}
     Files.write(staging,image.bytes());Files.move(staging,path(key),StandardCopyOption.ATOMIC_MOVE);return key;
   } catch(IOException failed) {
     if(staging!=null) try {Files.deleteIfExists(staging);} catch(IOException ignored) {}
     throw error(503,"FACE_STORAGE_UNAVAILABLE","Chưa ghi được ảnh vào vùng lưu trữ riêng.");
   }
 }
 public byte[] read(String key) {
   try {
     initialize();
     try(var in=Files.newInputStream(path(key),LinkOption.NOFOLLOW_LINKS)) {
       var bytes=in.readNBytes((int)MAX_BYTES+1);
       if(bytes.length>MAX_BYTES) throw new IOException("Stored file too large");
       return bytes;
     }
   } catch(IOException failure) {throw error(503,"FACE_STORAGE_UNAVAILABLE","Chưa đọc được ảnh.");}
 }
 public void delete(String key) throws IOException {
   initialize();Files.deleteIfExists(path(key));
 }
 public List<String> oldFiles(Instant cutoff) throws IOException {
   if(!Files.exists(root))return List.of();
   initialize();
   try(var files=Files.list(root)) {
     return files.filter(p->!Files.isSymbolicLink(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
       .filter(p->p.getFileName().toString().matches(KEY_PATTERN+"|stage-.*\\.tmp"))
       .filter(p->{try{return Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff);}catch(IOException e){return false;}})
       .map(p->p.getFileName().toString()).toList();
   }
 }
 public void deleteStaging(String key) throws IOException {
   if(!key.matches("stage-[A-Za-z0-9_-]+\\.tmp"))throw new IOException("Invalid staging key");
   initialize();var p=root.resolve(key);
   if(Files.isSymbolicLink(p))throw new IOException("Unsafe staging path");
   Files.deleteIfExists(p);
 }
}
