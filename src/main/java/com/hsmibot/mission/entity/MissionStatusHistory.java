package com.hsmibot.mission.entity;

import com.hsmibot.account.entity.Account;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @Entity @Table(name="mission_status_history")
public class MissionStatusHistory {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="history_id") private Long historyId;
    @ManyToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(name="mission_id") private Mission mission;
    @Column(name="from_status") private String fromStatus;
    @Column(name="to_status", nullable=false) private String toStatus;
    @Column(name="reason", length=500) private String reason;
    @Column(name="source", nullable=false, length=32) private String source;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="changed_by_account_id") private Account changedBy;
    @Column(name="occurred_at", nullable=false) private LocalDateTime occurredAt;
    @Column(name="created_at", nullable=false) private LocalDateTime createdAt;
}
