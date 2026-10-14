package com.hsmibot.face.entity;

import com.hsmibot.common.entity.AuditableEntity;
import com.hsmibot.house.entity.HouseMember;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "face_profile")
public class FaceProfile extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_profile_id")
    private Long faceProfileId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_member_id")
    private HouseMember houseMember;

    @Column(name = "profile_name")
    private String profileName;

    @Column(name = "face_embedding", columnDefinition = "text")
    private String faceEmbedding;

    @Column(name = "image_url")
    private String imageUrl;

    @Column(name = "status")
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private FaceStatus status;

    @Column(name = "requires_owner_activation", nullable = false)
    private boolean requiresOwnerActivation;
}
