package com.hsmibot.auth.repository;

import com.hsmibot.auth.entity.AccountIdentity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface AccountIdentityRepository extends JpaRepository<AccountIdentity, Long> {
    Optional<AccountIdentity> findByProviderAndProviderSubject(String provider, String subject);
    Optional<AccountIdentity> findByAccountAccountIdAndProvider(Long accountId, String provider);
}
