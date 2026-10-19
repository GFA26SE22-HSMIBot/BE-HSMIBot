package com.hsmibot.mission.entity;
import jakarta.persistence.*;
import lombok.*;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="robot_execution_reservation")
public class RobotReservation {
    @Id private Long robotId;
    @Column(nullable=false,unique=true) private Long missionId;
}
