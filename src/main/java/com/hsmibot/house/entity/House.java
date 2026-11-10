package com.hsmibot.house.entity;

import com.hsmibot.account.entity.Account;
import com.hsmibot.common.entity.AuditableEntity;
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
@Table(name = "house")
public class House extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "house_id")
    private Long houseId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_account_id")
    private Account ownerAccount;

    @Column(name = "house_name")
    private String houseName;

    @Column(name = "address")
    private String address;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "status")
    private String status;

    /** The Map the House's Robot navigates on; changed only by a Robot-confirmed activation. Same House (composite FK). */
    @Column(name = "active_map_id")
    private Long activeMapId;

    /** The Active Map before the last activation; the rollback target. */
    @Column(name = "previous_active_map_id")
    private Long previousActiveMapId;
}
