package com.hsmibot.workflow.library;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.Map;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="house_workflow_binding")
public class HouseWorkflowBinding {
    @io.swagger.v3.oas.annotations.media.Schema(description="ID Binding",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long bindingId;
    @io.swagger.v3.oas.annotations.media.Schema(description="House sở hữu Binding",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Long houseId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Version cụ thể được chọn, không tự nâng cấp",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Long versionId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Workflow House được tạo và validate từ Version",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Column(nullable=false) private Long workflowId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Tên Workflow gắn với Binding",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Transient private String workflowName;
    @io.swagger.v3.oas.annotations.media.Schema(description="Loại Workflow gắn với Binding",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Transient private String workflowType;
    @io.swagger.v3.oas.annotations.media.Schema(description="Số phiên bản thư viện đã gắn",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Transient private Integer versionNo;
    @io.swagger.v3.oas.annotations.media.Schema(description="Tham số đã được kiểm tra theo Version",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable=false,columnDefinition="jsonb") private Map<String,Object> parameters;
    @io.swagger.v3.oas.annotations.media.Schema(description="Cho phép tạo Mission mới",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    private boolean enabled;
    @io.swagger.v3.oas.annotations.media.Schema(description="Cho MEMBER chạy và điều khiển Mission tự tạo",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    private boolean memberExecutionEnabled;
    @io.swagger.v3.oas.annotations.media.Schema(description="Phiên bản chống ghi đè đồng thời",accessMode=io.swagger.v3.oas.annotations.media.Schema.AccessMode.READ_ONLY)
    @Version private long revision;
}
