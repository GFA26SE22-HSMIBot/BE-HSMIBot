package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.GatewayMessage; import org.springframework.data.jpa.repository.JpaRepository; import java.util.*;
public interface GatewayMessageRepository extends JpaRepository<GatewayMessage,Long> { Optional<GatewayMessage> findByMessageId(String messageId); }
