package com.hsmibot.workflow.library;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="workflow_definition")
public class LibraryDefinition {
    @io.swagger.v3.oas.annotations.media.Schema(description="ID Definition dùng chung",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long definitionId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Key thư viện duy nhất, không chứa dữ liệu House",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false,unique=true,length=100) private String definitionKey;
    @io.swagger.v3.oas.annotations.media.Schema(description="Tên hiển thị Definition",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private String name;
    @io.swagger.v3.oas.annotations.media.Schema(description="Thời điểm tạo UTC",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Instant createdAt;
}
