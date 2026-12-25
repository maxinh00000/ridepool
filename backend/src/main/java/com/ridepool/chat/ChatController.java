package com.ridepool.chat;

import com.ridepool.chat.ChatService.MessageView;
import com.ridepool.common.TenantContext;
import com.ridepool.common.UnauthenticatedException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Chat over REST (history, sending) and over STOMP (sending from an open socket). */
@RestController
public class ChatController {

    public record SendRequest(@NotBlank String body) {}

    private final ChatService chat;

    public ChatController(ChatService chat) {
        this.chat = chat;
    }

    @GetMapping("/api/v1/groups/{groupId}/messages")
    public List<MessageView> history(@PathVariable UUID groupId,
                                     @RequestParam(required = false) Long afterId,
                                     @RequestParam(defaultValue = "50") int limit) {
        return chat.history(TenantContext.tenantId(), TenantContext.userId(), groupId, afterId, limit);
    }

    @PostMapping("/api/v1/groups/{groupId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public MessageView send(@PathVariable UUID groupId, @Valid @RequestBody SendRequest req) {
        return chat.send(TenantContext.tenantId(), TenantContext.userId(), groupId, req.body());
    }

    /** STOMP: client sends to /app/groups/{groupId}/messages; everyone subscribed to the group topic receives it. */
    @MessageMapping("/groups/{groupId}/messages")
    public void sendOverSocket(@DestinationVariable UUID groupId, @Payload SendRequest req, Principal principal) {
        if (!(principal instanceof StompPrincipal p)) throw new UnauthenticatedException("Not authenticated");
        chat.send(p.tenantId(), p.userId(), groupId, req.body());
    }
}
