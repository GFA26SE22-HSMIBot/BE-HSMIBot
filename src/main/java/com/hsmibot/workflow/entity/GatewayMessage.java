package com.hsmibot.workflow.entity;
import com.hsmibot.common.entity.AuditableEntity; import com.hsmibot.robot.entity.Robot; import jakarta.persistence.*; import lombok.*; import java.time.LocalDateTime;
@Entity @Table(name="gateway_message") @Getter @Setter @NoArgsConstructor
public class GatewayMessage extends AuditableEntity { @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long gatewayMessageId; @Column(name="message_id",nullable=false,unique=true) String messageId; @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="step_run_id") StepRun stepRun; @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="robot_id") Robot robot; @Column(name="ack_status") String ackStatus; @Column(name="payload_hash") String payloadHash; @Column(name="received_at") LocalDateTime receivedAt; }
