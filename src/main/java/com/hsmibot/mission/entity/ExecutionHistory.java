package com.hsmibot.mission.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="mission_execution_history")
public class ExecutionHistory {
    @io.swagger.v3.oas.annotations.media.Schema(description="ID lịch sử tăng dần",example="1")
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @io.swagger.v3.oas.annotations.media.Schema(description="Mission liên quan",example="1")
    @Column(nullable=false) private Long missionId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Step thực thi nếu sự kiện thuộc Step",example="10")
    private Long missionStepId;
    @io.swagger.v3.oas.annotations.media.Schema(description="Loại sự kiện thực thi",example="DISPATCH_INTENT")
    @Column(nullable=false,length=64) private String kind;
    @io.swagger.v3.oas.annotations.media.Schema(description="JSON chuỗi chi tiết sự kiện; không thực thi nội dung")
    @Column(nullable=false,columnDefinition="text") private String details;
    @io.swagger.v3.oas.annotations.media.Schema(description="Thời điểm UTC",format="date-time")
    @Column(nullable=false) private LocalDateTime occurredAt;
}
