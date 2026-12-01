package com.hsmibot.conversation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "ai_conversation_message")
public class AiConversationMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "message_id")
    private Long messageId;

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    @Column(name = "sender", nullable = false, length = 16)
    private String sender;

    @Column(name = "content", nullable = false, columnDefinition = "text")
    private String content;

    @Column(name = "input_type", nullable = false, length = 8)
    private String inputType;

    @Column(name = "metadata_json", nullable = false, columnDefinition = "text")
    private String metadataJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
