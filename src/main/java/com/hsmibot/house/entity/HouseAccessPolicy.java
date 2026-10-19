package com.hsmibot.house.entity;
import jakarta.persistence.*;
import lombok.*;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="house_access_policy")
public class HouseAccessPolicy {
    @Id private Long houseId;
    private boolean memberLiveViewEnabled;
    private boolean memberHistoryEnabled;
    private boolean memberMediaEnabled;
    @Version private long revision;
}
