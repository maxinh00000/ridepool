package com.ridepool.chat;

import com.ridepool.auth.TokenService;
import com.ridepool.group.GroupService;
import com.ridepool.safety.SuspensionMarker;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

/**
 * WebSocket security:
 * <ul>
 *   <li>CONNECT must carry {@code Authorization: Bearer <jwt>}; the verified identity is attached to the session.</li>
 *   <li>SUBSCRIBE is allowed only to /topic/groups/{id} of a group the user belongs to.</li>
 *   <li>SEND is checked again in ChatService (membership), so a stale subscription cannot post.</li>
 * </ul>
 */
@Component
public class StompAuthInterceptor implements ChannelInterceptor {

    private static final Pattern GROUP_TOPIC = Pattern.compile("^/topic/groups/([0-9a-fA-F-]{36})$");

    private final JwtDecoder jwtDecoder;
    private final GroupService groups;
    private final SuspensionMarker suspended;

    public StompAuthInterceptor(JwtDecoder jwtDecoder, @Lazy GroupService groups, SuspensionMarker suspended) {
        this.jwtDecoder = jwtDecoder;
        this.groups = groups;
        this.suspended = suspended;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;

        switch (accessor.getCommand()) {
            case CONNECT -> accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization")));
            case SUBSCRIBE -> authorizeSubscribe(accessor);
            case SEND -> requireUser(accessor);
            default -> { }
        }
        return message;
    }

    private StompPrincipal authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessageDeliveryException("Missing bearer token");
        }
        try {
            Jwt jwt = jwtDecoder.decode(header.substring(7));
            StompPrincipal p = new StompPrincipal(UUID.fromString(jwt.getClaimAsString(TokenService.CLAIM_TENANT)),
                    UUID.fromString(jwt.getSubject()));
            if (suspended.isSuspended(p.userId())) throw new MessageDeliveryException("Account suspended");
            return p;
        } catch (JwtException | IllegalArgumentException e) {
            throw new MessageDeliveryException("Invalid token");
        }
    }

    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        StompPrincipal user = requireUser(accessor);
        String destination = accessor.getDestination();
        Matcher m = destination == null ? null : GROUP_TOPIC.matcher(destination);
        if (m == null || !m.matches()) throw new MessageDeliveryException("Subscription not allowed");
        try {
            groups.requireMemberGroup(UUID.fromString(m.group(1)), user.tenantId(), user.userId());
        } catch (RuntimeException notMember) {
            throw new MessageDeliveryException("Not a member of this group");
        }
    }

    private static StompPrincipal requireUser(StompHeaderAccessor accessor) {
        if (accessor.getUser() instanceof StompPrincipal p) return p;
        throw new MessageDeliveryException("Not authenticated");
    }
}
