package com.hsmibot.conversation.api;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

public final class AiConversationDtos {
    private AiConversationDtos() {}

    public record Summary(Long id, String title, Instant createdAt, Instant updatedAt, String lastMessage) {}

    public record Bootstrap(List<Summary> conversations, Conversation activeConversation) {}

    public record Conversation(Long id, String title, Instant createdAt, Instant updatedAt,
                               List<Message> messages) {}

    public record Message(Long id, String sender, String text, String inputType,
                          JsonNode metadata, Instant createdAt) {}

    public record CreateRequest(String title) {}

    public record AppendMessageRequest(String sender, String text, String inputType, JsonNode metadata) {}
}
