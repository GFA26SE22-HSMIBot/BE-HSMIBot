package com.hsmibot.workflow.entity;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.mission.entity.MissionStep;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
@Entity @Table(name="gateway_command") @Getter @Setter @NoArgsConstructor
public class GatewayCommand {
 @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="command_id") private Long commandId;
 @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="robot_id") private Robot robot;
 @OneToOne(fetch=FetchType.LAZY) @JoinColumn(name="mission_step_id",nullable=false) private MissionStep missionStep;
 @Column(name="command_key",unique=true) private String commandKey;
 @Column(nullable=false) private String transport="MQTT";
 private String action;
 @Column(columnDefinition="text") private String payload;
 private String status;
 @Column(name="expires_at") private LocalDateTime expiresAt;
 @Column(name="delivered_at") private LocalDateTime deliveredAt;
 @Column(name="acked_at") private LocalDateTime ackedAt;
 private int attempts;
 @Column(name="created_at") private LocalDateTime createdAt;
}
