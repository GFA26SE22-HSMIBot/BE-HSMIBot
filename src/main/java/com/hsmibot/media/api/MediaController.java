package com.hsmibot.media.api;

import com.hsmibot.media.service.MediaService;
import com.hsmibot.media.service.MediaThumbnailService;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import java.io.InputStream;
import java.io.IOException;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/media")
@Tag(name = "Alert, Media & History", description = "Media của capture độc lập, alert hoặc mission event.")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Thiếu hoặc sai JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="ADMIN bị chặn; cần membership ACTIVE, quyền OWNER khi ghi metadata/phân phối Alert, chính sách House cho MEMBER khi đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}")))
})
public class MediaController {
    private final MediaService service;
    private final com.hsmibot.media.service.MediaUploadService uploads;
    private final MediaThumbnailService thumbnails;
    private final CurrentAccountResolver accounts;
    public MediaController(MediaService service, CurrentAccountResolver accounts, com.hsmibot.media.service.MediaUploadService uploads, MediaThumbnailService thumbnails) { this.service = service; this.accounts = accounts; this.uploads = uploads; this.thumbnails = thumbnails; }
    @Operation(operationId = "listMediaByAlert", summary = "Liệt kê media của cảnh báo", description = "Yêu cầu Bearer JWT và quyền nhận alert. Chỉ trả metadata/reference, không kiểm tra file tồn tại và không tải file.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/alert/{alertId}") public com.hsmibot.common.api.ApiResponse<List<MediaResponse>> byAlert(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long alertId) { return com.hsmibot.common.api.ApiResponse.of(service.byAlert(accounts.resolve(p,h), alertId)); }
    @Operation(operationId = "listMediaByEvent", summary = "Liệt kê media của mission event", description = "Trả ApiResponse; danh sách metadata nằm trong data.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Mission event not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/event/{eventId}") public com.hsmibot.common.api.ApiResponse<List<MediaResponse>> byEvent(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long eventId) { return com.hsmibot.common.api.ApiResponse.of(service.byEvent(accounts.resolve(p,h), eventId)); }
    @Operation(operationId = "createMediaMetadata", summary = "Tạo metadata media", description = "Trả ApiResponse; Media ID do Backend cấp trong data.id.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Metadata đã tạo", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"mediaType\":\"IMAGE\"}}"))), @ApiResponse(responseCode="400", description="Dữ liệu không hợp lệ hoặc trùng reference", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Exactly one alertId or missionEventId is required\",\"fieldErrors\":{}}"))), @ApiResponse(responseCode="404", description="Reference không tồn tại hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @PostMapping public com.hsmibot.common.api.ApiResponse<MediaResponse> create(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @Valid @RequestBody MediaRequest request) { return com.hsmibot.common.api.ApiResponse.of(service.create(accounts.resolve(p,h), request)); }
    @Operation(operationId = "deleteMedia", summary = "Xóa Media", description = "Xóa object và cập nhật metadata/accounting; trả 204 khi hoàn tất.")
    @ApiResponses({@ApiResponse(responseCode="204", description="Object và metadata đã xóa; accounting đã final"), @ApiResponse(responseCode="409", description="MEDIA_STREAM_IN_USE", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"MEDIA_STREAM_IN_USE\",\"message\":\"Media is being downloaded; retry later.\",\"fieldErrors\":{}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/{id}") public org.springframework.http.ResponseEntity<Void> delete(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long id) { service.delete(accounts.resolve(p,h), id); return org.springframework.http.ResponseEntity.noContent().build(); }
    @Operation(operationId="updateMediaUploadStatus",summary="Cập nhật trạng thái upload thông thường",description="Không xác nhận file đã publish. Endpoint này không thể đặt AVAILABLE, MISSING hoặc DELETED; chỉ upload service, kiểm tra filesystem và delete flow được đặt các trạng thái đó.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Trạng thái đã cập nhật",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"uploadStatus\":\"PENDING\"}}"))),@ApiResponse(responseCode="400",description="Trạng thái hoặc transition không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Invalid upload status transition\",\"fieldErrors\":{}}")))})
    @ApiResponse(responseCode="409",description="CAPTURE_STATUS_MANAGED: capture độc lập chỉ nhận trạng thái từ capture/upload APIs",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_STATUS_MANAGED\",\"message\":\"Use capture result and durable upload APIs.\",\"fieldErrors\":{}}")))
    @PatchMapping("/{id}/upload-status") public com.hsmibot.common.api.ApiResponse<MediaResponse> uploadStatus(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long h,@PathVariable Long id,@Valid @RequestBody MediaUploadStatusRequest req){return com.hsmibot.common.api.ApiResponse.of(service.uploadStatus(accounts.resolve(p,h),id,req));}
    @Operation(operationId="pinMedia",summary="Giữ lại media (không tự động xóa)",description="OWNER của House. Media pinned không bao giờ bị retention xóa; chỉ evidence ROBOT_EVENT có thời hạn.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Đã pin",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":7,\"mediaSource\":\"ROBOT_EVENT\",\"pinned\":true}}"))),@ApiResponse(responseCode="409",description="MEDIA_DELETED: file đã bị xóa",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"MEDIA_DELETED\",\"message\":\"Media đã bị xóa.\",\"fieldErrors\":{}}"))),@ApiResponse(responseCode="404",description="Không tìm thấy",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @PutMapping("/{id}/pin") public com.hsmibot.common.api.ApiResponse<MediaResponse> pin(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@PathVariable Long id){return com.hsmibot.common.api.ApiResponse.of(service.pin(accounts.resolve(p,h),id,true));}
    @Operation(operationId="unpinMedia",summary="Bỏ giữ media",description="OWNER của House. Evidence ROBOT_EVENT trở lại thời hạn tính từ lúc upload; media khác vẫn không tự động xóa.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Đã bỏ pin",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":7,\"mediaSource\":\"ROBOT_EVENT\",\"pinned\":false}}"))),@ApiResponse(responseCode="409",description="MEDIA_DELETED: file đã bị xóa",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"MEDIA_DELETED\",\"message\":\"Media đã bị xóa.\",\"fieldErrors\":{}}"))),@ApiResponse(responseCode="404",description="Không tìm thấy",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/{id}/pin") public com.hsmibot.common.api.ApiResponse<MediaResponse> unpin(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@PathVariable Long id){return com.hsmibot.common.api.ApiResponse.of(service.pin(accounts.resolve(p,h),id,false));}
    @Operation(operationId="downloadMediaContent",summary="Tải nội dung media",description="Trả bytes media kèm ETag và Cache-Control private, no-cache để trình duyệt luôn xác thực lại quyền đọc và nhận 304 khi nội dung không đổi.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Bytes media",content=@Content(mediaType="application/octet-stream",schema=@Schema(type="string",format="binary"))),@ApiResponse(responseCode="304",description="ETag chưa đổi (khi không dùng Range), dùng bản cache đã xác thực của trình duyệt"),@ApiResponse(responseCode="404",description="Không tồn tại, chưa AVAILABLE hoặc không có quyền",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/{id}/content") public ResponseEntity<StreamingResponseBody> content(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@io.swagger.v3.oas.annotations.Parameter(description="Media ID AVAILABLE; cần membership ACTIVE và chính sách MEDIA cho MEMBER",required=true,example="7") @PathVariable Long id,@RequestHeader(value="Range",required=false) String range,@RequestHeader(value=HttpHeaders.IF_NONE_MATCH,required=false) String ifNoneMatch){
        var file=uploads.download(accounts.resolve(p,h),id); if(file.stream()==null) throw new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.NOT_FOUND,"MEDIA_MISSING","Không tìm thấy file media."); long size=file.size()==null?-1:file.size(); long start=0,end=size<0?-1:size-1; boolean partial=false;
        String etag=contentEtag(id,size,file.sha256());
        if(range==null && etag!=null && etagMatches(ifNoneMatch,etag)){
            close(file.stream());
            return ResponseEntity.status(org.springframework.http.HttpStatus.NOT_MODIFIED).eTag(etag).header(HttpHeaders.CACHE_CONTROL,"private, no-cache").build();
        }
        if(range!=null){
            if(size<0||!range.matches("bytes=\\d*-\\d*")){close(file.stream());return ResponseEntity.status(416).header(HttpHeaders.CONTENT_RANGE,"bytes */"+Math.max(size,0)).build();}
            String[] bounds=range.substring(6).split("-",-1);
            try{if(bounds[0].isEmpty()){long suffix=Long.parseLong(bounds[1]);if(suffix<=0)throw new NumberFormatException();start=Math.max(0,size-suffix);}else{start=Long.parseLong(bounds[0]);end=bounds[1].isEmpty()?size-1:Math.min(size-1,Long.parseLong(bounds[1]));}if(start>=size||end<start){close(file.stream());return ResponseEntity.status(416).header(HttpHeaders.CONTENT_RANGE,"bytes */"+size).build();}}catch(NumberFormatException ex){close(file.stream());return ResponseEntity.status(416).header(HttpHeaders.CONTENT_RANGE,"bytes */"+size).build();}
            partial=true;
        }
        long offset=start,length=size<0?-1:end-start+1;
        StreamingResponseBody body=out->{try(InputStream in=file.stream()){if(offset>0)in.skipNBytes(offset);if(length<0)in.transferTo(out);else{byte[] b=new byte[64*1024];long remaining=length;while(remaining>0){int n=in.read(b,0,(int)Math.min(b.length,remaining));if(n<0)break;out.write(b,0,n);remaining-=n;}}}};
        var response=ResponseEntity.status(partial?206:200).header(HttpHeaders.CONTENT_DISPOSITION,"inline").header("Accept-Ranges","bytes").header(HttpHeaders.CACHE_CONTROL,"private, no-cache").contentType(MediaType.parseMediaType(file.contentType()));
        if(etag!=null)response.eTag(etag);
        if(length>=0)response.contentLength(length);if(partial)response.header(HttpHeaders.CONTENT_RANGE,"bytes "+start+"-"+end+"/"+size);return response.body(body);
    }
    private static String contentEtag(Long id,long size,String sha256){
        if(sha256!=null && !sha256.isBlank()) return "\"media-"+id+"-"+sha256+"\"";
        return size>=0 ? "\"media-"+id+"-"+size+"\"" : null;
    }
    private static boolean etagMatches(String header,String etag){
        if(header==null || header.isBlank() || etag==null) return false;
        String stripped=etag.startsWith("W/")?etag.substring(2):etag;
        for(String raw:header.split(",")){
            String token=raw.trim();
            if("*".equals(token)) return true;
            String candidate=token.startsWith("W/")?token.substring(2).trim():token;
            if(etag.equals(candidate) || stripped.equals(candidate)) return true;
        }
        return false;
    }
    private static void close(java.io.InputStream in){try{in.close();}catch(java.io.IOException ignored){}}
    @Operation(operationId="downloadMediaThumbnail",summary="Tải thumbnail JPEG của media ảnh",description="Ảnh thu nhỏ (tối đa 640px cạnh dài) được Backend tạo một lần và cache trên VPS. Dùng cho lưới thư viện capture thay vì tải file gốc full-size. Media VIDEO trả 415.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Bytes thumbnail JPEG",content=@Content(mediaType="image/jpeg",schema=@Schema(type="string",format="binary"))),@ApiResponse(responseCode="304",description="ETag chưa đổi, dùng bản cache của trình duyệt"),@ApiResponse(responseCode="404",description="Không tồn tại, chưa AVAILABLE hoặc không có quyền",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"MEDIA_NOT_AVAILABLE\",\"message\":\"Media chưa sẵn sàng.\",\"fieldErrors\":{}}"))),@ApiResponse(responseCode="415",description="Media không phải ảnh",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"THUMBNAIL_UNSUPPORTED\",\"message\":\"Chỉ tạo thumbnail cho media ảnh.\",\"fieldErrors\":{}}")))})
    @GetMapping("/{id}/thumbnail") public ResponseEntity<Resource> thumbnail(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@io.swagger.v3.oas.annotations.Parameter(description="Media ID AVAILABLE thuộc loại ảnh",required=true,example="7") @PathVariable Long id,@RequestHeader(value=HttpHeaders.IF_NONE_MATCH,required=false) String ifNoneMatch){
        MediaThumbnailService.Thumbnail thumb=thumbnails.get(accounts.resolve(p,h),id);
        if(ifNoneMatch!=null && ifNoneMatch.contains(thumb.etag()))
            return ResponseEntity.status(org.springframework.http.HttpStatus.NOT_MODIFIED).eTag(thumb.etag()).header(HttpHeaders.CACHE_CONTROL,"private, max-age=86400").build();
        return ResponseEntity.ok().eTag(thumb.etag()).header(HttpHeaders.CACHE_CONTROL,"private, max-age=86400")
                .contentType(MediaType.IMAGE_JPEG).contentLength(thumb.path().toFile().length()).body(new FileSystemResource(thumb.path()));
    }
    @Operation(operationId="legacyMediaDownloadUrl",summary="URL cũ đã ngừng phát hành",description="Sau khi kiểm tra quyền House, endpoint trả 410 để client tải bằng content API có Bearer authorization.")
    @ApiResponse(responseCode="410",description="Dùng GET /api/media/{id}/content với Bearer JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"LOCAL_MEDIA_REQUIRES_AUTHENTICATED_CONTENT\",\"message\":\"Hãy tải media qua content API có xác thực.\",\"fieldErrors\":{}}")))
    @GetMapping("/{id}/download-url") public void downloadUrl(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@PathVariable Long id,@RequestParam(defaultValue="300") int expiresIn){uploads.downloadUrl(accounts.resolve(p,h),id,expiresIn);}
}
