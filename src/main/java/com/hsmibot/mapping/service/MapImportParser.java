package com.hsmibot.mapping.service;

import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.EndpointType;
import com.hsmibot.mapping.entity.ZoneType;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.util.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class MapImportParser {
 public static final int PGM_LIMIT=25*1024*1024, YAML_LIMIT=64*1024;
 private final MapGeometry geometry;
 public MapImportParser(MapGeometry geometry){this.geometry=geometry;}
 public record Raster(int width,int height,byte[] png) {}
 public record Parsed(RobotMap metadata,List<EndpointCreate> endpoints,List<ZoneCreate> zones,Map<String,byte[]> files) {}
 public byte[] file(MultipartFile file,int limit) {
   if(file==null||file.isEmpty())throw error(400,"INVALID_MAP_FILE","Thiếu file bản đồ.");
   if(file.getSize()>limit)throw error(413,"FILE_TOO_LARGE","File bản đồ vượt giới hạn.");
   try(var in=file.getInputStream()) {
     var bytes=in.readNBytes(limit+1);if(bytes.length>limit)throw error(413,"FILE_TOO_LARGE","File bản đồ vượt giới hạn.");return bytes;
   } catch(IOException failed){throw error(400,"INVALID_MAP_FILE","Không đọc được file bản đồ.");}
 }
 private static void bytes(byte[] b,int limit) {
   if(b==null||b.length==0)throw error(400,"INVALID_MAP_FILE","Thiếu file bản đồ.");
   if(b.length>limit)throw error(413,"FILE_TOO_LARGE","File bản đồ vượt giới hạn.");
 }
 @SuppressWarnings("unchecked")
 public Map<String,Object> yaml(byte[] bytes) {
   try {
     var options=new LoaderOptions();options.setAllowDuplicateKeys(false);options.setMaxAliasesForCollections(0);
     options.setNestingDepthLimit(16);options.setCodePointLimit(YAML_LIMIT);
     var data=new Yaml(new SafeConstructor(options)).load(new ByteArrayInputStream(bytes));
     if(!(data instanceof Map<?,?> map)||map.keySet().stream().anyMatch(k->!(k instanceof String)))
       throw error(400,"INVALID_MAP_METADATA","YAML cần object với key chuỗi.");
     return (Map<String,Object>)map;
   } catch(org.yaml.snakeyaml.error.YAMLException invalid){throw error(400,"INVALID_MAP_METADATA","YAML không hợp lệ, key trùng hoặc vượt giới hạn.");}
 }
 private String text(Object value) {
   if(!(value instanceof String s)||s.isBlank()||s.strip().length()>255)throw error(400,"INVALID_MAP_METADATA","Key/frame không hợp lệ.");
   return s.strip();
 }
 private BigDecimal number(Object value) {
   if(!(value instanceof Number n))throw error(400,"INVALID_MAP_METADATA","Tọa độ/metadata phải là số.");
   try {var d=new BigDecimal(n.toString());geometry.number(d);return d;}
   catch(NumberFormatException bad){throw error(400,"INVALID_MAP_METADATA","Số không hữu hạn.");}
 }
 private EndpointType endpointType(Object value) {
   if(value==null)throw error(400,"INVALID_MAP_METADATA","Thiếu endpoint_type.");
   if(!(value instanceof String s))throw error(400,"INVALID_MAP_METADATA","endpoint_type không hợp lệ.");
   try{return EndpointType.valueOf(s.strip().toUpperCase(Locale.ROOT));}
   catch(IllegalArgumentException bad){throw error(400,"INVALID_MAP_METADATA","endpoint_type chỉ nhận WAYPOINT, CHARGER, PARK hoặc EXIT.");}
 }
 private ZoneType zoneType(Object value) {
   if(value==null)throw error(400,"INVALID_MAP_METADATA","Thiếu zone_type.");
   if(!(value instanceof String s))throw error(400,"INVALID_MAP_METADATA","zone_type không hợp lệ.");
   try{return ZoneType.valueOf(s.strip().toUpperCase(Locale.ROOT));}
   catch(IllegalArgumentException bad){throw error(400,"INVALID_MAP_METADATA","zone_type chỉ nhận KEEP_OUT, SPEED hoặc FREE_SPEED.");}
 }
 private Map<String,Object> object(Object value) {
   if(!(value instanceof Map<?,?> m)||m.keySet().stream().anyMatch(k->!(k instanceof String)))
     throw error(400,"INVALID_MAP_METADATA","Cấu hình phải là object.");
   @SuppressWarnings("unchecked") var result=(Map<String,Object>)m;return result;
 }
 public Parsed parse(MultipartFile pgmFile,MultipartFile mapFile,MultipartFile epFile,MultipartFile zoneFile) {
   return parse(file(pgmFile,PGM_LIMIT),file(mapFile,YAML_LIMIT),file(epFile,YAML_LIMIT),file(zoneFile,YAML_LIMIT));
 }
 /** Same validation for an in-memory bundle (Mapping Studio promote) as for the multipart upload. */
 public Parsed parse(byte[] pgm,byte[] mapBytes,byte[] epBytes,byte[] zoneBytes) {
   bytes(pgm,PGM_LIMIT);bytes(mapBytes,YAML_LIMIT);bytes(epBytes,YAML_LIMIT);bytes(zoneBytes,YAML_LIMIT);
   var raster=pgm(pgm);var meta=yaml(mapBytes);var eps=yaml(epBytes);var zs=yaml(zoneBytes);
   String key=text(eps.get("map_id"));if(!key.equals(text(zs.get("map_id"))))throw error(400,"INVALID_MAP_METADATA","map_id của Endpoint và Zone không khớp.");
   String image=text(meta.get("image"));
   if(!image.matches("[A-Za-z0-9_.-]+\\.pgm")||image.equals(".."))throw error(400,"INVALID_MAP_METADATA","image chỉ được là tên PGM, không phải đường dẫn hoặc URL.");
   var origin=meta.get("origin");if(!(origin instanceof List<?> list)||list.size()!=3)
     throw error(400,"INVALID_MAP_METADATA","origin phải gồm x, y, yaw.");
   var resolution=number(meta.get("resolution"));if(resolution.signum()<=0)throw error(400,"INVALID_MAP_METADATA","resolution phải lớn hơn 0.");
   var negate=number(meta.get("negate"));if(negate.compareTo(BigDecimal.ZERO)!=0&&negate.compareTo(BigDecimal.ONE)!=0)
     throw error(400,"INVALID_MAP_METADATA","negate chỉ nhận 0 hoặc 1.");
   var free=number(meta.get("free_thresh"));var occupied=number(meta.get("occupied_thresh"));
   if(free.signum()<0||occupied.compareTo(BigDecimal.ONE)>0||free.compareTo(occupied)>=0)
     throw error(400,"INVALID_MAP_METADATA","Ngưỡng occupancy phải 0 <= free < occupied <= 1.");
   String mode=text(meta.getOrDefault("mode","trinary"));
   if(!Set.of("trinary","scale","raw").contains(mode))throw error(400,"INVALID_MAP_METADATA","mode chưa được hỗ trợ.");
   var m=new RobotMap();m.setRobotMapKey(key);m.setFrameId("map");m.setResolution(resolution);
   m.setOriginX(number(list.get(0)));m.setOriginY(number(list.get(1)));m.setOriginYaw(number(list.get(2)));
   m.setWidth(raster.width());m.setHeight(raster.height());
   var rawEndpoints=object(eps.get("endpoints"));var rawZones=object(zs.get("zones"));
   if(rawEndpoints.size()>1000||rawZones.size()>1000)throw error(400,"INVALID_MAP_METADATA","Tối đa 1000 Endpoint và 1000 Zone.");
   var endpoints=new ArrayList<EndpointCreate>();var endpointKeys=new HashSet<String>();
   for(var entry:rawEndpoints.entrySet()){
     String endpointKey=text(entry.getKey());if(!endpointKeys.add(endpointKey))throw error(400,"DUPLICATE_KEY","Key Endpoint trùng sau chuẩn hóa.");
     var v=object(entry.getValue());String frame=text(v.getOrDefault("frame_id","map"));var type=endpointType(v.get("endpoint_type"));
     var x=number(v.get("x"));var y=number(v.get("y"));var yaw=number(v.get("yaw"));
     geometry.frame(m,frame);geometry.bounds(m,new Point(x,y));
     endpoints.add(new EndpointCreate(endpointKey,endpointKey,type,frame,x,y,yaw));
   }
   var zones=new ArrayList<ZoneCreate>();var zoneKeys=new HashSet<String>();
   for(var entry:rawZones.entrySet()){
     String zoneKey=text(entry.getKey());if(!zoneKeys.add(zoneKey))throw error(400,"DUPLICATE_KEY","Key Zone trùng sau chuẩn hóa.");
     var v=object(entry.getValue());String frame=text(v.getOrDefault("frame_id","map"));var type=zoneType(v.get("zone_type"));
     Object wall=v.getOrDefault("wall_following_enabled",false);if(!(wall instanceof Boolean))throw error(400,"INVALID_MAP_METADATA","wall_following_enabled phải là boolean.");
     if(!(v.get("polygon") instanceof List<?> raw))throw error(400,"INVALID_POLYGON","Thiếu polygon.");
     var points=new ArrayList<Point>();for(var item:raw){var p=object(item);points.add(new Point(number(p.get("x")),number(p.get("y"))));}
     var poly=geometry.validate(m,frame,points,(Boolean)wall);
     for(var other:zones)geometry.disjointInteriors(poly,geometry.polygon(other.polygon()));
     zones.add(new ZoneCreate(zoneKey,zoneKey,type,frame,(Boolean)wall,points));
   }
   if(endpoints.size()>1000||zones.size()>1000)throw error(400,"INVALID_MAP_METADATA","Tối đa 1000 Endpoint và 1000 Zone.");
   return new Parsed(m,endpoints,zones,Map.of("map.pgm",pgm,"map.yaml",mapBytes,"endpoints.yaml",epBytes,"zones.yaml",zoneBytes,"map.png",raster.png()));
 }
 public record PgmHeader(String format,int width,int height,int max) {}
 /** Header tokens only (magic, width, height, maxval); pixels are checked by {@link #pgm(byte[])}. */
 public PgmHeader header(byte[] bytes) {
   try {
     var reader=new PgmReader(bytes);String format=reader.token();
     return new PgmHeader(format,Integer.parseInt(reader.token()),Integer.parseInt(reader.token()),Integer.parseInt(reader.token()));
   } catch(IllegalArgumentException|IndexOutOfBoundsException invalid){
     throw error(400,"INVALID_MAP_FILE","PGM sai header, pixel, kích thước hoặc độ dài.");
   }
 }
 /** P2/P5, comments, 8/16-bit samples; P5 delimiter must not consume whitespace-valued pixels. */
 public Raster pgm(byte[] bytes) {
   try {
     var reader=new PgmReader(bytes);String format=reader.token();
     if(!Set.of("P2","P5").contains(format))throw new IllegalArgumentException();
     int width=Integer.parseInt(reader.token()),height=Integer.parseInt(reader.token()),max=Integer.parseInt(reader.token());
     if(width<=0||height<=0||(long)width*height>25_000_000||max<1||max>65535)throw new IllegalArgumentException();
     var image=new BufferedImage(width,height,BufferedImage.TYPE_BYTE_GRAY);int count=width*height;
     if(format.equals("P5")) {
       reader.binaryDelimiter();long expected=(long)count*(max>255?2:1);
       if(bytes.length-reader.index!=expected)throw new IllegalArgumentException();
     }
     for(int i=0;i<count;i++){
       int value=format.equals("P2")?Integer.parseInt(reader.token()):reader.sample(max>255);
       if(value<0||value>max)throw new IllegalArgumentException();
       image.getRaster().setSample(i%width,i/width,0,(int)Math.round(value*255.0/max));
     }
     if(format.equals("P2")){reader.skip();if(reader.index!=bytes.length)throw new IllegalArgumentException();}
     var out=new ByteArrayOutputStream();if(!ImageIO.write(image,"png",out))throw new IOException();
     return new Raster(width,height,out.toByteArray());
   } catch(IOException|IllegalArgumentException|IndexOutOfBoundsException invalid){
     throw error(400,"INVALID_MAP_FILE","PGM sai header, pixel, kích thước hoặc độ dài.");
   }
 }
 private static class PgmReader {
   final byte[] bytes;int index;
   PgmReader(byte[] b){bytes=b;}
   boolean white(int c){return c==32||c==9||c==10||c==13||c==12||c==11;}
   void skip(){while(index<bytes.length){if(white(bytes[index]&255)){index++;continue;}if(bytes[index]=='#'){while(index<bytes.length&&bytes[index]!=10)index++;continue;}break;}}
   String token(){skip();int start=index;while(index<bytes.length&&!white(bytes[index]&255)&&bytes[index]!='#')index++;
     if(start==index||index-start>32)throw new IllegalArgumentException();return new String(bytes,start,index-start,StandardCharsets.US_ASCII);}
   void binaryDelimiter(){if(index>=bytes.length||!white(bytes[index]&255))throw new IllegalArgumentException();
     int c=bytes[index++]&255;if(c==13&&index<bytes.length&&bytes[index]==10)index++;}
   int sample(boolean wide){int n=bytes[index++]&255;return wide?(n<<8)|(bytes[index++]&255):n;}
 }
}
