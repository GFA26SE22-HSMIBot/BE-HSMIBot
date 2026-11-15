package com.hsmibot.mapping.service;

import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.mapping.entity.MapBlueprintVersion;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapBlueprintVersionRepository;
import com.hsmibot.mapping.repository.MapRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Stores and versions manual 1:1 2D architectural floorplan blueprints per SLAM RobotMap. */
@Service
public class MapBlueprintService {

    private static final String STATUS_APPLIED = "APPLIED";
    private static final String STATUS_DRAFT = "DRAFT";

    private final HouseAccess access;
    private final MapRepository maps;
    private final MapBlueprintVersionRepository versions;
    private final JsonMapper json;
    private final Clock clock;

    public MapBlueprintService(
            HouseAccess access,
            MapRepository maps,
            MapBlueprintVersionRepository versions,
            JsonMapper json,
            Clock clock) {
        this.access = access;
        this.maps = maps;
        this.versions = versions;
        this.json = json;
        this.clock = clock;
    }

    /** Not read-only because HouseAccess.lock acquires a House row lock rejected on read-only connections in PostgreSQL. */
    @Transactional
    public BlueprintView getBlueprint(Long accountId, Long houseId, Long mapId) {
        requirePositive(houseId);
        requirePositive(mapId);
        access.lock(houseId);
        access.member(accountId, houseId);
        RobotMap map = requireMap(houseId, mapId);
        return toBlueprintView(map);
    }

    @Transactional
    public BlueprintView saveBlueprint(Long accountId, Long houseId, Long mapId, SaveBlueprintRequest request) {
        requirePositive(houseId);
        requirePositive(mapId);
        access.lock(houseId);
        access.owner(accountId, houseId);
        RobotMap map = requireMap(houseId, mapId);

        String targetStatus = normalizeStatus(request.status());
        String normalizedJson = normalizeAndValidateJsonObject(request.blueprintJson());
        String title = sanitizeTitle(request.title(), targetStatus);

        Instant now = clock.instant();
        int nextVersionNo = versions.findMaxVersionNoByMapId(mapId) + 1;

        MapBlueprintVersion version = new MapBlueprintVersion();
        version.setMap(map);
        version.setHouseId(houseId);
        version.setVersionNo(nextVersionNo);
        version.setStatus(targetStatus);
        version.setTitle(title);
        version.setBlueprintJson(normalizedJson);
        version.setCreatedByAccountId(accountId);
        version.setCreatedAt(now);
        versions.saveAndFlush(version);

        if (STATUS_APPLIED.equals(targetStatus)) {
            map.setBlueprintData(normalizedJson);
            map.setUpdatedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
            maps.saveAndFlush(map);
        }

        return toBlueprintView(map);
    }

    /** Not read-only because HouseAccess.lock acquires a House row lock. */
    @Transactional
    public List<BlueprintVersionView> listVersions(Long accountId, Long houseId, Long mapId) {
        requirePositive(houseId);
        requirePositive(mapId);
        access.lock(houseId);
        access.member(accountId, houseId);
        RobotMap map = requireMap(houseId, mapId);

        Long appliedVersionId = resolveAppliedVersionId(map);
        return versions.findByMapMapIdOrderByVersionIdDesc(mapId).stream()
                .map(v -> new BlueprintVersionView(
                        v.getVersionId(),
                        map.getMapId(),
                        v.getVersionNo(),
                        v.getStatus(),
                        v.getTitle(),
                        v.getBlueprintJson(),
                        v.getCreatedByAccountId(),
                        v.getCreatedAt(),
                        Objects.equals(v.getVersionId(), appliedVersionId)))
                .toList();
    }

    @Transactional
    public BlueprintView restoreVersion(Long accountId, Long houseId, Long mapId, Long versionId) {
        requirePositive(houseId);
        requirePositive(mapId);
        requirePositive(versionId);
        access.lock(houseId);
        access.owner(accountId, houseId);
        RobotMap map = requireMap(houseId, mapId);

        MapBlueprintVersion source = versions.findByVersionIdAndMapMapId(versionId, mapId)
                .orElseThrow(() -> HouseAccess.error(404, "BLUEPRINT_VERSION_NOT_FOUND", "Không tìm thấy phiên bản bản vẽ 2D."));

        Instant now = clock.instant();
        int nextVersionNo = versions.findMaxVersionNoByMapId(mapId) + 1;

        MapBlueprintVersion restored = new MapBlueprintVersion();
        restored.setMap(map);
        restored.setHouseId(houseId);
        restored.setVersionNo(nextVersionNo);
        restored.setStatus(STATUS_APPLIED);
        restored.setTitle(buildRestoreTitle(source));
        restored.setBlueprintJson(source.getBlueprintJson());
        restored.setCreatedByAccountId(accountId);
        restored.setCreatedAt(now);
        versions.saveAndFlush(restored);

        map.setBlueprintData(source.getBlueprintJson());
        map.setUpdatedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        maps.saveAndFlush(map);

        return toBlueprintView(map);
    }

    private BlueprintView toBlueprintView(RobotMap map) {
        var latest = versions.findTopByMapMapIdOrderByVersionIdDesc(map.getMapId()).orElse(null);
        Long appliedVersionId = resolveAppliedVersionId(map);
        String appliedJson = map.getBlueprintData();
        String draftJson = latest != null ? latest.getBlueprintJson() : appliedJson;
        String draftStatus = latest != null ? latest.getStatus() : (appliedJson != null ? STATUS_APPLIED : null);
        Long latestVersionId = latest != null ? latest.getVersionId() : null;
        Instant updatedAt = latest != null
                ? latest.getCreatedAt()
                : (map.getUpdatedAt() != null ? map.getUpdatedAt().toInstant(ZoneOffset.UTC) : null);

        return new BlueprintView(
                map.getMapId(),
                map.getHouse().getHouseId(),
                appliedJson,
                draftJson,
                draftStatus,
                appliedVersionId,
                latestVersionId,
                updatedAt);
    }

    private Long resolveAppliedVersionId(RobotMap map) {
        if (map.getBlueprintData() == null) {
            return null;
        }
        return versions.findTopByMapMapIdAndStatusOrderByVersionIdDesc(map.getMapId(), STATUS_APPLIED)
                .map(MapBlueprintVersion::getVersionId)
                .orElse(null);
    }

    private RobotMap requireMap(Long houseId, Long mapId) {
        return maps.findByMapIdAndHouseHouseId(mapId, houseId)
                .orElseThrow(() -> HouseAccess.error(404, "MAP_NOT_FOUND", "Không tìm thấy Map trong House này."));
    }

    private static void requirePositive(Long id) {
        if (id == null || id <= 0) {
            throw HouseAccess.error(400, "INVALID_REQUEST", "ID phải là số dương.");
        }
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return STATUS_APPLIED;
        }
        String normalized = status.strip().toUpperCase(Locale.ROOT);
        if (!STATUS_APPLIED.equals(normalized) && !STATUS_DRAFT.equals(normalized)) {
            throw HouseAccess.error(400, "VALIDATION_FAILED", "Trạng thái lưu bản vẽ phải là APPLIED hoặc DRAFT.");
        }
        return normalized;
    }

    private String normalizeAndValidateJsonObject(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            throw HouseAccess.error(400, "VALIDATION_FAILED", "Nội dung bản vẽ không được để trống.");
        }
        try {
            JsonNode tree = json.readTree(rawJson);
            if (tree == null || !tree.isObject()) {
                throw HouseAccess.error(400, "VALIDATION_FAILED", "Bản vẽ 2D phải là JSON object hợp lệ.");
            }
            return json.writeValueAsString(tree);
        } catch (JacksonException ex) {
            throw HouseAccess.error(400, "VALIDATION_FAILED", "JSON bản vẽ 2D không hợp lệ.");
        }
    }

    private static String sanitizeTitle(String title, String status) {
        if (title == null || title.isBlank()) {
            return STATUS_DRAFT.equals(status) ? "Bản nháp" : "Áp dụng bản đồ 2D";
        }
        String stripped = title.strip();
        return stripped.length() > 120 ? stripped.substring(0, 120) : stripped;
    }

    private static String buildRestoreTitle(MapBlueprintVersion source) {
        String prefix = "Khôi phục từ v" + source.getVersionNo();
        if (source.getTitle() == null || source.getTitle().isBlank()) {
            return prefix;
        }
        String combined = prefix + ": " + source.getTitle().strip();
        return combined.length() > 120 ? combined.substring(0, 120) : combined;
    }
}
