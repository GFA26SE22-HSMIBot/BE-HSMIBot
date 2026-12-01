package com.hsmibot.conversation.repository;

import com.hsmibot.conversation.entity.AiConversation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AiConversationRepository extends JpaRepository<AiConversation, Long> {
    interface SummaryRow {
        Long getConversationId();
        String getTitle();
        Instant getCreatedAt();
        Instant getUpdatedAt();
        String getLastMessage();
    }

    @Query(value = """
            SELECT c.conversation_id AS "conversationId", c.title AS title,
                   c.created_at AS "createdAt", c.updated_at AS "updatedAt",
                   (SELECT m.content FROM ai_conversation_message m
                    WHERE m.conversation_id = c.conversation_id
                    ORDER BY m.message_id DESC LIMIT 1) AS "lastMessage"
            FROM ai_conversation c
            WHERE c.account_id = :accountId AND c.house_id = :houseId
            ORDER BY c.updated_at DESC, c.conversation_id DESC
            LIMIT 100
            """, nativeQuery = true)
    List<SummaryRow> listSummaries(@Param("accountId") Long accountId, @Param("houseId") Long houseId);

    Optional<AiConversation> findByConversationIdAndAccountIdAndHouseId(
            Long conversationId, Long accountId, Long houseId);
}
