package com.hsmibot.face.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public final class FaceGalleryDtos {
    private FaceGalleryDtos() {}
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
