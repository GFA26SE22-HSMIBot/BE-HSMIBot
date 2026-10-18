package com.hsmibot.security;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
public interface ReauthenticationRepository extends JpaRepository<Reauthentication,String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select r from Reauthentication r where r.tokenHash=:hash")
    Optional<Reauthentication> lock(@Param("hash") String hash);
}
