package com.ridepool.safety;

import com.ridepool.safety.BlockRepository.BlockedUser;
import com.ridepool.safety.SafetyService.ReportView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Members' safety tools: block (private) and report (reviewed by an admin). */
@RestController
public class SafetyController {

    public record ReportRequest(@NotNull UUID userId, @NotNull ReportReason reason, String details, Boolean block) {}

    private final SafetyService safety;

    public SafetyController(SafetyService safety) {
        this.safety = safety;
    }

    @GetMapping("/api/v1/blocks")
    public List<BlockedUser> blocked() {
        return safety.blocked();
    }

    @PutMapping("/api/v1/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void block(@PathVariable UUID userId) {
        safety.block(userId);
    }

    @DeleteMapping("/api/v1/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(@PathVariable UUID userId) {
        safety.unblock(userId);
    }

    @PostMapping("/api/v1/groups/{groupId}/reports")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportView report(@PathVariable UUID groupId, @Valid @RequestBody ReportRequest req) {
        return safety.report(groupId, req.userId(), req.reason(), req.details(), Boolean.TRUE.equals(req.block()));
    }
}
