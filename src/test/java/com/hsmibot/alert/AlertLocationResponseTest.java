package com.hsmibot.alert;

import com.hsmibot.alert.api.AlertLocationResponse;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mission.entity.MissionEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AlertLocationResponseTest {
    @Test
    void usesExplicitAlertZone() {
        House house = house(10L, "Nhà chính");
        RobotMap map = map(20L, "Tầng 1", house);
        Zone zone = zone(30L, "kitchen", map);
        Alert alert = new Alert();
        alert.setZone(zone);

        AlertLocationResponse location = AlertLocationResponse.from(alert);

        assertThat(location.houseId()).isEqualTo(10L);
        assertThat(location.mapId()).isEqualTo(20L);
        assertThat(location.zoneId()).isEqualTo(30L);
        assertThat(location.zoneKey()).isEqualTo("kitchen");
    }

    @Test
    void fallsBackToLegacyMissionEventZone() {
        House house = house(11L, "Nhà phụ");
        RobotMap map = map(21L, "Tầng 2", house);
        Zone zone = zone(31L, "garage", map);
        MissionEvent event = new MissionEvent();
        event.setDetectedZone(zone);
        Alert alert = new Alert();
        alert.setMissionEvent(event);

        AlertLocationResponse location = AlertLocationResponse.from(alert);

        assertThat(location.houseId()).isEqualTo(11L);
        assertThat(location.mapId()).isEqualTo(21L);
        assertThat(location.zoneId()).isEqualTo(31L);
        assertThat(location.zoneKey()).isEqualTo("garage");
    }

    private static House house(Long id, String name) {
        House house = new House();
        house.setHouseId(id);
        house.setHouseName(name);
        return house;
    }

    private static RobotMap map(Long id, String name, House house) {
        RobotMap map = new RobotMap();
        map.setMapId(id);
        map.setMapName(name);
        map.setFrameId("map");
        map.setHouse(house);
        return map;
    }

    private static Zone zone(Long id, String key, RobotMap map) {
        Zone zone = new Zone();
        zone.setZoneId(id);
        zone.setZoneKey(key);
        zone.setFrameId("map");
        zone.setMap(map);
        return zone;
    }
}
