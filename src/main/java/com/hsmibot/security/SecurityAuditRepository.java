package com.hsmibot.security;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;
public interface SecurityAuditRepository extends JpaRepository<SecurityAuditEvent,UUID> {}
