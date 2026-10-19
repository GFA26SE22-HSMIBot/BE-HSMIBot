package com.hsmibot.workflow.library;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.Optional;
public interface LibraryDefinitionRepository extends JpaRepository<LibraryDefinition,Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select d from LibraryDefinition d where d.definitionId=:id")
    Optional<LibraryDefinition> lock(@Param("id") Long id);
}
