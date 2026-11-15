package com.hsmibot.mapping.repository;

import com.hsmibot.mapping.entity.MapBlueprintVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface MapBlueprintVersionRepository extends JpaRepository<MapBlueprintVersion, Long> {

    List<MapBlueprintVersion> findByMapMapIdOrderByVersionIdDesc(Long mapId);

    Optional<MapBlueprintVersion> findByVersionIdAndMapMapId(Long versionId, Long mapId);

    Optional<MapBlueprintVersion> findTopByMapMapIdOrderByVersionIdDesc(Long mapId);

    Optional<MapBlueprintVersion> findTopByMapMapIdAndStatusOrderByVersionIdDesc(Long mapId, String status);

    @Query("select coalesce(max(v.versionNo), 0) from MapBlueprintVersion v where v.map.mapId = :mapId")
    int findMaxVersionNoByMapId(@Param("mapId") Long mapId);
}
