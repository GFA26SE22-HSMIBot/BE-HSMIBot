package com.hsmibot.conversation.service;

import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.conversation.api.AiConversationDtos;
import com.hsmibot.conversation.entity.AiConversation;
import com.hsmibot.conversation.entity.AiConversationMessage;
import com.hsmibot.conversation.repository.AiConversationMessageRepository;
import com.hsmibot.conversation.repository.AiConversationRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

@Service
public class AiConversationService {
    private static final int MAX_METADATA_BYTES = 32 * 1024;
    private final AiConversationRepository conversations;
    private final AiConversationMessageRepository messages;
    private final AccountRepository accounts;
    private final HouseRepository houses;
    private final HouseAccess access;
    private final HousePolicyService policies;
    private final JsonMapper json;

    public AiConversationService(AiConversationRepository conversations,
                                AiConversationMessageRepository messages,
                                AccountRepository accounts,
                                HouseRepository houses,
                                HouseAccess access,
                                JsonMapper json) {
        this(conversations, messages, accounts, houses, access, null, json);
    }

    @Autowired
    public AiConversationService(AiConversationRepository conversations,
                                AiConversationMessageRepository messages,
                                AccountRepository accounts,
                                HouseRepository houses,
                                HouseAccess access,
                                HousePolicyService policies,
                                JsonMapper json) {
        this.conversations = conversations;
        this.messages = messages;
        this.accounts = accounts;
        this.houses = houses;
        this.access = access;
        this.policies = policies;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<AiConversationDtos.Summary> list(Long accountId, Long houseId) {
        authorize(accountId, houseId);
        return conversations.listSummaries(accountId, houseId).stream()
                .map(row -> new AiConversationDtos.Summary(row.getConversationId(), row.getTitle(),
                        row.getCreatedAt(), row.getUpdatedAt(), row.getLastMessage()))
                .toList();
    }

    @Transactional(readOnly = true)
    public AiConversationDtos.Bootstrap bootstrap(Long accountId, Long houseId) {
        authorize(accountId, houseId);
        List<AiConversationDtos.Summary> summaries = conversations.listSummaries(accountId, houseId).stream()
                .map(row -> new AiConversationDtos.Summary(row.getConversationId(), row.getTitle(),
                        row.getCreatedAt(), row.getUpdatedAt(), row.getLastMessage()))
                .toList();
        if (summaries.isEmpty()) return new AiConversationDtos.Bootstrap(summaries, null);

        AiConversation active = find(accountId, houseId, summaries.get(0).id());
        List<AiConversationDtos.Message> history = messages.findRecentByConversationId(active.getConversationId())
                .stream()
                .map(this::messageView)
                .toList();
        return new AiConversationDtos.Bootstrap(summaries, view(active, history));
    }

    @Transactional
    public AiConversationDtos.Conversation create(Long accountId, Long houseId, AiConversationDtos.CreateRequest request) {
        authorize(accountId, houseId);
        Instant now = Instant.now();
        AiConversation conversation = new AiConversation();
        conversation.setAccountId(accountId);
        conversation.setHouseId(houseId);
        conversation.setTitle(normalizeTitle(request == null ? null : request.title()));
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);
        conversations.saveAndFlush(conversation);
        return view(conversation, List.of());
    }

    @Transactional(readOnly = true)
    public AiConversationDtos.Conversation get(Long accountId, Long houseId, Long conversationId) {
        authorize(accountId, houseId);
        AiConversation conversation = find(accountId, houseId, conversationId);
        List<AiConversationDtos.Message> history = messages
                .findRecentByConversationId(conversationId).stream()
                .map(this::messageView)
                .toList();
        return view(conversation, history);
    }

    @Transactional
    public AiConversationDtos.Conversation append(Long accountId, Long houseId, Long conversationId,
                                                  AiConversationDtos.AppendMessageRequest request) {
        authorize(accountId, houseId);
        AiConversation conversation = find(accountId, houseId, conversationId);
        if (request == null || request.text() == null || request.text().isBlank() || request.text().length() > 10_000) {
            throw error(400, "INVALID_CONVERSATION_MESSAGE", "Tin nhắn phải có nội dung và tối đa 10.000 ký tự.");
        }
        String sender = request.sender() == null ? "" : request.sender().toUpperCase();
        if (!sender.equals("USER") && !sender.equals("ASSISTANT")) {
            throw error(400, "INVALID_CONVERSATION_SENDER", "Người gửi tin nhắn không hợp lệ.");
        }
        String inputType = request.inputType() == null ? "TEXT" : request.inputType().toUpperCase();
        if (!inputType.equals("VOICE") && !inputType.equals("TEXT")) {
            throw error(400, "INVALID_CONVERSATION_INPUT_TYPE", "Loại đầu vào không hợp lệ.");
        }

        String metadataJson = "{}";
        if (request.metadata() != null && !request.metadata().isNull()) {
            try {
                byte[] metadataBytes = json.writeValueAsBytes(request.metadata());
                if (metadataBytes.length > MAX_METADATA_BYTES) {
                    throw error(400, "CONVERSATION_METADATA_TOO_LARGE", "Thông tin kèm theo tin nhắn vượt quá giới hạn.");
                }
                metadataJson = new String(metadataBytes, java.nio.charset.StandardCharsets.UTF_8);
            } catch (ApiException exception) {
                throw exception;
            } catch (Exception exception) {
                throw error(400, "INVALID_CONVERSATION_METADATA", "Thông tin kèm theo tin nhắn không hợp lệ.");
            }
        }

        Instant now = Instant.now();
        AiConversationMessage message = new AiConversationMessage();
        message.setConversationId(conversationId);
        message.setSender(sender);
        message.setContent(request.text().trim());
        message.setInputType(inputType);
        message.setMetadataJson(metadataJson);
        message.setCreatedAt(now);
        messages.saveAndFlush(message);

        if (sender.equals("USER") && messages.countByConversationId(conversationId) == 1) {
            conversation.setTitle(normalizeTitle(request.text()));
        }
        conversation.setUpdatedAt(now);
        conversations.save(conversation);
        return view(conversation, List.of(messageView(message)));
    }

    @Transactional
    public void delete(Long accountId, Long houseId, Long conversationId) {
        authorize(accountId, houseId);
        conversations.delete(find(accountId, houseId, conversationId));
    }

    private void authorize(Long accountId, Long houseId) {
        var account = accounts.findById(accountId)
                .orElseThrow(() -> error(401, "UNAUTHORIZED", "Vui lòng đăng nhập lại."));
        AuthService.requireEligible(account);
        if (account.getSystemRole() == SystemRole.ADMIN) {
            var house = houses.findById(houseId)
                    .orElseThrow(() -> error(404, "HOUSE_NOT_FOUND", "Không tìm thấy nhà."));
            if (!"ACTIVE".equals(house.getStatus())) {
                throw error(403, "HOUSE_ACCESS_DENIED", "Nhà không hoạt động.");
            }
            return;
        }
        if (policies != null) {
            policies.require(accountId, houseId, HousePolicyService.Permission.ROBOT_COMMAND);
        } else {
            access.owner(accountId, houseId);
        }
    }

    private AiConversation find(Long accountId, Long houseId, Long conversationId) {
        return conversations.findByConversationIdAndAccountIdAndHouseId(conversationId, accountId, houseId)
                .orElseThrow(() -> error(404, "AI_CONVERSATION_NOT_FOUND", "Không tìm thấy hội thoại."));
    }

    private AiConversationDtos.Message messageView(AiConversationMessage message) {
        try {
            return new AiConversationDtos.Message(message.getMessageId(), message.getSender(), message.getContent(),
                    message.getInputType(), json.readTree(message.getMetadataJson()), message.getCreatedAt());
        } catch (Exception exception) {
            throw error(500, "AI_CONVERSATION_DATA_INVALID", "Không thể đọc dữ liệu tin nhắn.");
        }
    }

    private AiConversationDtos.Conversation view(AiConversation conversation, List<AiConversationDtos.Message> history) {
        return new AiConversationDtos.Conversation(conversation.getConversationId(), conversation.getTitle(),
                conversation.getCreatedAt(), conversation.getUpdatedAt(), history);
    }

    private String normalizeTitle(String value) {
        if (value == null || value.isBlank()) return "Hội thoại mới";
        String normalized = value.trim().replaceAll("\\s+", " ");
        return normalized.length() <= 200 ? normalized : normalized.substring(0, 197) + "...";
    }

    private ApiException error(int status, String code, String message) {
        return new ApiException(HttpStatus.valueOf(status), code, message);
    }
}
