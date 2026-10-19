package com.hsmibot.security;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="security_audit_event")
public class SecurityAuditEvent {
    @io.swagger.v3.oas.annotations.media.Schema(description="UUID sự kiện audit",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Id private UUID eventId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Account thực hiện; null cho bootstrap nội bộ",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    private Long actorAccountId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Tên thao tác quản trị",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String action;
    @io.swagger.v3.oas.annotations.media.Schema(description="Loại đối tượng",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String targetType;
    @io.swagger.v3.oas.annotations.media.Schema(description="ID đối tượng dạng chuỗi",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String targetId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Kết quả thao tác; SUCCESS cho sự kiện đã commit",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String outcome;
    @io.swagger.v3.oas.annotations.media.Schema(description="Lý do quản trị; không chứa secret",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(length=1000) private String reason;
    @io.swagger.v3.oas.annotations.media.Schema(description="Thời điểm UTC",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Instant occurredAt;
    @io.swagger.v3.oas.annotations.media.Schema(description="ID liên kết audit trong cùng HTTP request; null khi CLI",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(length=64) private String correlationId;
}
