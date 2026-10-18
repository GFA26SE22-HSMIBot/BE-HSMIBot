package com.hsmibot.workflow.library;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.Map;
import java.time.Instant;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="workflow_version")
public class LibraryVersion {
    @io.swagger.v3.oas.annotations.media.Schema(description="ID Version dùng chung",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long versionId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Definition sở hữu Version",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Long definitionId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Số version tăng dần từ 1",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private int versionNo;
    @io.swagger.v3.oas.annotations.media.Schema(description="DRAFT, PUBLISHED hoặc WITHDRAWN",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String status;
    @io.swagger.v3.oas.annotations.media.Schema(description="Blueprint đã kiểm tra; nội dung bất biến sau PUBLISHED",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable=false,columnDefinition="jsonb") private Map<String,Object> definitionDocument;
    @io.swagger.v3.oas.annotations.media.Schema(description="Thời điểm tạo UTC",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Instant createdAt;
}
