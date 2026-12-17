package com.hsmibot.mapping.service;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class MapStorage {
 private static final Set<String> NAMES=Set.of("map.pgm","map.yaml","endpoints.yaml","zones.yaml","map.png");
 private final Path root;
 private final Cache<String, StoredImage> images;
 public MapStorage(@Value("${app.mapping.storage-root:./var/private-maps}") String path,
                   @Value("${app.mapping.image-cache-bytes:16777216}") long cacheBytes) {
   images = Caffeine.newBuilder().maximumWeight(cacheBytes)
       .weigher((String key, StoredImage image) -> image.bytes.length + 128).build();
   root=Path.of(path).toAbsolutePath().normalize();
   if(root.getNameCount()<2||Path.of("").toAbsolutePath().normalize().startsWith(root)||
     Path.of(System.getProperty("user.home")).toAbsolutePath().normalize().startsWith(root))
     throw new IllegalArgumentException("Map storage must be a dedicated directory.");
 }
 private void initialize() throws IOException {
   Files.createDirectories(root);if(!root.toRealPath().equals(root)||Files.isSymbolicLink(root))throw new IOException("Unsafe root");
   permissions(root,"rwx------");
 }
 private void permissions(Path p,String mode) throws IOException {
   try{Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(mode));}catch(UnsupportedOperationException ignored){}
 }
 private Path bundle(String key) throws IOException {
   if(key==null||!key.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))throw new IOException("Invalid key");
   var p=root.resolve(key);if(Files.isSymbolicLink(p))throw new IOException("Unsafe bundle");return p;
 }
 public String write(Map<String,byte[]> files) {
   String key=UUID.randomUUID().toString();
   try {
     initialize();var dir=bundle(key);Files.createDirectory(dir);permissions(dir,"rwx------");
     if(!files.keySet().equals(NAMES))throw new IOException("Incomplete bundle");
     for(var entry:files.entrySet()) {
       var p=dir.resolve(entry.getKey());Files.write(p,entry.getValue(),StandardOpenOption.CREATE_NEW);permissions(p,"rw-------");
     }
     return key;
   } catch(IOException failed) {
     try{delete(key);}catch(IOException ignored){}
     throw error(503,"MAP_STORAGE_UNAVAILABLE","Không lưu được file bản đồ.");
   }
 }
 public byte[] read(String key,String name) {
   try {
     if(!NAMES.contains(name))throw new IOException("Invalid name");
     initialize();var path=bundle(key).resolve(name);
     if(Files.isSymbolicLink(path))throw new IOException("Unsafe file");
     try(var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
       int limit=32*1024*1024;var bytes=in.readNBytes(limit+1);if(bytes.length>limit)throw new IOException("Oversized file");return bytes;
     }
   } catch(IOException failed){throw error(503,"MAP_STORAGE_UNAVAILABLE","Không đọc được file bản đồ.");}
 }
 record StoredImage(byte[] bytes, String etag) {
   @Override public byte[] bytes() { return bytes.clone(); }
 }
 StoredImage image(String key) {
   if (key == null) throw error(503,"MAP_STORAGE_UNAVAILABLE","Map image unavailable.");
   return images.get(key, bundleKey -> {
     byte[] bytes = read(bundleKey, "map.png");
     return new StoredImage(bytes, "\"" + digest(bytes) + "\"");
   });
 }
 private static String digest(byte[] bytes) {
   try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
   catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
 }
 public void delete(String key) throws IOException {
   initialize();var dir=bundle(key);if(!Files.exists(dir))return;
   // Never recurse or delete unknown names: only our five generated files and exact UUID directory.
   for(var name:NAMES) {
     var p=dir.resolve(name);if(Files.isSymbolicLink(p))throw new IOException("Unsafe file");
     Files.deleteIfExists(p);
   }
   Files.delete(dir);
   images.invalidate(key);
 }
 public List<String> oldBundles(Instant cutoff) throws IOException {
   if(!Files.exists(root))return List.of();initialize();
   try(var entries=Files.list(root)) {
     return entries.filter(p->Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))
       .filter(p->p.getFileName().toString().matches("[a-f0-9-]{36}"))
       .filter(p->{try{return Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff);}catch(IOException e){return false;}})
       .map(p->p.getFileName().toString()).toList();
   }
 }
}
