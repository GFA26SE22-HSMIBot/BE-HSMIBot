package com.hsmibot.schedule.entity;
import jakarta.persistence.*; import lombok.*; import java.time.LocalDateTime;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="schedule_outbox")
public class ScheduleOutbox {
 @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="outbox_id") private Long outboxId;
 @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="schedule_id",nullable=false) private Schedule schedule;
 @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="execution_id",nullable=false) private ScheduleExecution execution;
 @Column(name="house_id",nullable=false) private Long houseId; @Column(name="event_type",nullable=false) private String eventType; @Column(nullable=false,columnDefinition="text") private String payload;
 @Column(nullable=false) private String status; @Column(nullable=false) private int attempts; @Column(name="created_at",nullable=false) private LocalDateTime createdAt; @Column(name="published_at") private LocalDateTime publishedAt;
}
