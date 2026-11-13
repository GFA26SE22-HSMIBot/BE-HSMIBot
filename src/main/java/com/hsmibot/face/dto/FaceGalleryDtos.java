package com.hsmibot.face.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.time.Instant;

public final class FaceGalleryDtos {
    private FaceGalleryDtos() {}
    @Schema(name="HouseFaceGallerySyncResponse")
    public record SyncStatusResponse(@Schema(description="Robots hien tai cua House, khong co anh/embedding") List<SyncStatus> data) {}
    @Schema(name="FaceGallerySyncReport",description="ACK sau atomic publish tren Pi; READY chi sau khi embedding san sang. Khong gui vector hay duong dan local")
    public record SyncReport(
        @Schema(description="House trong manifest",requiredMode=Schema.RequiredMode.REQUIRED) Long houseId,
        @Schema(description="Version da ap dung",pattern="[0-9a-f]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String version,
        @Schema(description="Trang thai Pi",allowableValues={"IMAGES_READY","READY","ERROR"},requiredMode=Schema.RequiredMode.REQUIRED) String state,
        @Schema(description="So anh trong manifest, 0..500",requiredMode=Schema.RequiredMode.REQUIRED) Integer imageCount,
        @Schema(description="SHA-256 weights; bat buoc khi READY",pattern="[0-9a-f]{64}") String modelFingerprint,
        @Schema(description="Chi AI_PROCESSING_FAILED hoac LOCAL_STORAGE_FAILED khi ERROR") String errorCode) {}
    @Schema(name="FaceGalleryRobotSyncStatus",description="Trang thai theo version hien tai; STALE sau 90 giay khong co ACK. SYNCED la ACK Pi, khong phai chat luong nhan dien")
    public record SyncStatus(
        @Schema(description="Robot ID") Long robotId,
        @Schema(description="House hien tai") Long houseId,
        @Schema(description="PENDING, IMAGES_READY, SYNCED, ERROR, STALE") String state,
        @Schema(description="Version Backend hien tai") String desiredVersion,
        @Schema(description="Version Pi bao, null neu chua ACK House nay") String appliedVersion,
        @Schema(description="So anh Backend hien tai") int imageCount,
        @Schema(description="Fingerprint Pi da bao, co the null") String modelFingerprint,
        @Schema(description="Ma loi gioi han, khong co thong tin ca nhan") String errorCode,
        @Schema(description="Thoi diem Backend nhan ACK; null neu chua co",format="date-time") Instant lastReportedAt) {}
    @Schema(name="RobotFaceGalleryResponse")
    public record ManifestResponse(@Schema(description="Full gallery snapshot") Manifest data) {}
    @Schema(name="RobotFaceGalleryImage",description="Anh dang ky da chuan hoa; khong phai anh camera tu capture")
    public record Image(
        @Schema(description="ID anh",example="7") Long imageId,
        @Schema(description="ID profile ACTIVE",example="5") Long faceProfileId,
        @Schema(description="ID thanh vien ACTIVE",example="3") Long houseMemberId,
        @Schema(description="Ten file do Backend sinh, khong chua ten nguoi") String fileName,
        @Schema(description="image/jpeg hoac image/png",example="image/jpeg") String contentType,
        @Schema(description="So byte sau chuan hoa",example="92834") long sizeBytes,
        @Schema(description="SHA-256 cua bytes chuan hoa",pattern="[0-9a-f]{64}") String sha256,
        @Schema(description="Chieu rong",example="640") int width,
        @Schema(description="Chieu cao",example="480") int height) {}
    @Schema(name="RobotFaceGalleryManifest",description="Full snapshot toi da 500 anh; danh sach rong la gallery rong hop le. Version la content hash, khong phai counter hay model fingerprint")
    public record Manifest(
        @Schema(description="Phien ban contract",example="1") int schemaVersion,
        @Schema(description="Robot da duoc provision",example="2") Long robotId,
        @Schema(description="House hien tai cua Robot",example="10") Long houseId,
        @Schema(description="SHA-256 cua snapshot co thu tu; thay doi khi scope/anh/trang thai thay doi",pattern="[0-9a-f]{64}") String version,
        @Schema(description="Anh AVAILABLE trong gallery ACTIVE, sap theo imageId") List<Image> images) {}
}
