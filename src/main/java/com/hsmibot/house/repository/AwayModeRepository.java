package com.hsmibot.house.repository;
import com.hsmibot.house.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface AwayModeRepository extends JpaRepository<AwayMode,Long> {
Optional<AwayMode> findByHouseHouseId(Long house);
}
