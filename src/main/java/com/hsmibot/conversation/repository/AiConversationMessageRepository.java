package com.hsmibot.conversation.repository;

import com.hsmibot.conversation.entity.AiConversationMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AiConversationMessageRepository extends JpaRepository<AiConversationMessage, Long> {
    @Query(value = "SELECT * FROM (SELECT * FROM ai_conversation_message " +
            "WHERE conversation_id = :conversationId ORDER BY message_id DESC LIMIT 500) recent " +
            "ORDER BY message_id ASC", nativeQuery = true)
    List<AiConversationMessage> findRecentByConversationId(@Param("conversationId") Long conversationId);

    long countByConversationId(Long conversationId);

    @Query(value = "SELECT content FROM ai_conversation_message WHERE conversation_id = :conversationId ORDER BY message_id DESC LIMIT 1", nativeQuery = true)
    String findLastContent(@Param("conversationId") Long conversationId);
}
