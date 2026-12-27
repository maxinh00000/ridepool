package com.ridepool.safety;

import com.ridepool.chat.ChatMessageRepository;
import com.ridepool.common.NotFoundException;
import com.ridepool.common.TenantContext;
import com.ridepool.group.GroupMemberRepository;
import com.ridepool.group.GroupService;
import com.ridepool.safety.BlockRepository.BlockedUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Blocking and reporting by members (docs/DESIGN.md section 13.2). */
@Service
public class SafetyService {

    private static final Logger log = LoggerFactory.getLogger(SafetyService.class);
    public static final int MAX_DETAILS = 1000;

    public record ReportView(UUID id, String status, boolean blocked, boolean alreadyReported) {}

    private final BlockRepository blocks;
    private final UserReportRepository reports;
    private final UserRepository users;
    private final GroupService groups;
    private final GroupMemberRepository members;
    private final ChatMessageRepository messages;
    private final SuspensionService suspensions;
    private final SafetyProperties props;
    private final Clock clock;

    public SafetyService(BlockRepository blocks, UserReportRepository reports, UserRepository users, GroupService groups,
                         GroupMemberRepository members, ChatMessageRepository messages, SuspensionService suspensions,
                         SafetyProperties props, Clock clock) {
        this.blocks = blocks;
        this.reports = reports;
        this.users = users;
        this.groups = groups;
        this.members = members;
        this.messages = messages;
        this.suspensions = suspensions;
        this.props = props;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ blocking

    /** Idempotent. Existing groups are not changed: the user can leave one; future matching keeps them apart. */
    @Transactional
    public void block(UUID otherId) {
        UUID me = TenantContext.userId();
        if (me.equals(otherId)) throw new IllegalArgumentException("You can't block yourself");
        users.findByIdAndTenantId(otherId, TenantContext.tenantId())
                .orElseThrow(() -> new NotFoundException("User " + otherId + " not found"));
        blocks.block(TenantContext.tenantId(), me, otherId);
    }

    @Transactional
    public void unblock(UUID otherId) {
        blocks.unblock(TenantContext.userId(), otherId);
    }

    @Transactional(readOnly = true)
    public List<BlockedUser> blocked() {
        return blocks.blockedBy(TenantContext.userId());
    }

    // ------------------------------------------------------------------ reporting

    /**
     * Report someone from a group the reporter is in. The reported person must be in that group, or
     * have written in its chat (they may have left since). This keeps reports tied to a real shared
     * ride: nobody can file reports against arbitrary members of their organization.
     *
     * <p>A second open report about the same person by the same reporter is not stored (it must not
     * count twice towards automatic suspension); the block still happens if asked for.
     */
    @Transactional
    public ReportView report(UUID groupId, UUID reportedId, ReportReason reason, String rawDetails, boolean alsoBlock) {
        UUID tenantId = TenantContext.tenantId();
        UUID me = TenantContext.userId();
        if (me.equals(reportedId)) throw new IllegalArgumentException("You can't report yourself");
        if (reason == null) throw new IllegalArgumentException("Choose a reason");
        String details = rawDetails == null ? null : rawDetails.strip();
        if (details != null && details.isEmpty()) details = null;
        if (details != null && details.length() > MAX_DETAILS) {
            throw new IllegalArgumentException("Details can be at most " + MAX_DETAILS + " characters");
        }
        if (reason == ReportReason.OTHER && details == null) throw new IllegalArgumentException("Tell us what happened");

        groups.requireMemberGroup(groupId, tenantId, me);   // 404 unless I'm in it
        boolean connected = members.isMember(groupId, reportedId) || messages.existsByGroupIdAndUserId(groupId, reportedId);
        if (!connected || users.findByIdAndTenantId(reportedId, tenantId).isEmpty()) {
            throw new NotFoundException("That person is not in this group");
        }

        if (alsoBlock) blocks.block(tenantId, me, reportedId);

        if (reports.existsByReporterIdAndReportedIdAndStatus(me, reportedId, UserReport.Status.OPEN)) {
            return new ReportView(null, UserReport.Status.OPEN.name(), alsoBlock, true);
        }
        Instant now = clock.instant();
        UserReport report = reports.save(new UserReport(tenantId, me, reportedId, groupId, reason, details, now));
        reports.flush();   // the partial unique index catches a concurrent duplicate here

        int threshold = props.autoSuspendReporters();
        if (threshold > 0) {
            long reporters = reports.countOpenReporters(reportedId, now.minus(props.reportWindow()));
            if (reporters >= threshold
                    && suspensions.suspend(reportedId, "Automatic: reported by " + reporters + " people")) {
                log.warn("User {} suspended automatically after reports from {} people", reportedId, reporters);
            }
        }
        return new ReportView(report.getId(), report.getStatus().name(), alsoBlock, false);
    }
}
