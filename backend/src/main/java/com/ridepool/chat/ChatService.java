package com.ridepool.chat;

import com.ridepool.common.RateLimitedException;
import com.ridepool.group.GroupService;
import com.ridepool.ratelimit.RateLimitProperties;
import com.ridepool.ratelimit.RateLimiter;
import com.ridepool.ratelimit.RateLimiter.Bucket;
import com.ridepool.ratelimit.RateLimiter.Decision;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Group chat (docs/DESIGN.md section 11). Messages are persisted first, then broadcast to
 * /topic/groups/{groupId}. Single node for now: the in-memory broker becomes Redis pub/sub when the
 * app runs on several nodes (milestone 2).
 */
@Service
public class ChatService {

    public static final int MAX_BODY = 2000;
    private static final int MAX_PAGE = 100;

    public record MessageView(long id, UUID groupId, UUID userId, String displayName, String body, Instant createdAt) {}

    private final ChatMessageRepository messages;
    private final GroupService groups;
    private final UserRepository users;
    private final SimpMessagingTemplate broker;
    private final RateLimiter limiter;

    public ChatService(ChatMessageRepository messages, GroupService groups, UserRepository users,
                       SimpMessagingTemplate broker, RateLimiter limiter) {
        this.messages = messages;
        this.groups = groups;
        this.users = users;
        this.broker = broker;
        this.limiter = limiter;
    }

    public static String topic(UUID groupId) {
        return "/topic/groups/" + groupId;
    }

    @Transactional
    public MessageView send(UUID tenantId, UUID userId, UUID groupId, String rawBody) {
        String body = rawBody == null ? "" : rawBody.strip();
        if (body.isEmpty()) throw new IllegalArgumentException("Message is empty");
        if (body.length() > MAX_BODY) throw new IllegalArgumentException("Message is longer than " + MAX_BODY + " characters");
        // Here rather than in RateLimitFilter, so messages sent over the WebSocket count too.
        Decision d = limiter.tryAcquire(new Bucket(RateLimitProperties.CHAT_USER, userId.toString()));
        if (!d.allowed()) {
            throw new RateLimitedException("You're sending messages too fast; try again " + RateLimitedException.in(d.retryAfter()) + ".",
                    d.retryAfter());
        }
        groups.requireMemberGroup(groupId, tenantId, userId);

        ChatMessage saved = messages.save(new ChatMessage(tenantId, groupId, userId, body));
        String name = users.findById(userId).map(AppUser::getDisplayName).orElse("Member");
        MessageView view = toView(saved, name);

        // Broadcast only after commit: subscribers never see a message that was rolled back.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                broker.convertAndSend(topic(groupId), view);
            }
        });
        return view;
    }

    @Transactional(readOnly = true)
    public List<MessageView> history(UUID tenantId, UUID userId, UUID groupId, Long afterId, int limit) {
        groups.requireMemberGroup(groupId, tenantId, userId);
        PageRequest page = PageRequest.of(0, Math.max(1, Math.min(limit, MAX_PAGE)));
        List<ChatMessage> rows;
        if (afterId != null) {
            rows = messages.findAfter(groupId, afterId, page);
        } else {
            rows = new ArrayList<>(messages.findLatest(groupId, page));
            Collections.reverse(rows);
        }
        Map<UUID, String> names = users.findByIdIn(rows.stream().map(ChatMessage::getUserId).distinct().toList()).stream()
                .collect(Collectors.toMap(AppUser::getId, AppUser::getDisplayName));
        return rows.stream().map(m -> toView(m, names.getOrDefault(m.getUserId(), "Member"))).toList();
    }

    private static MessageView toView(ChatMessage m, String name) {
        return new MessageView(m.getId(), m.getGroupId(), m.getUserId(), name, m.getBody(), m.getCreatedAt());
    }
}
