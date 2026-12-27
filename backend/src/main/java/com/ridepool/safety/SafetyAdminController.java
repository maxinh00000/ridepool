package com.ridepool.safety;

import com.ridepool.common.AdminToken;
import com.ridepool.common.NotFoundException;
import com.ridepool.tenant.Tenant;
import com.ridepool.tenant.TenantRepository;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Review queue for the platform admin (X-Admin-Token; not reachable from the internet). Per-tenant
 * moderators with their own sign-in replace this once tenants get admin roles (section 12).
 */
@RestController
public class SafetyAdminController {

    public record Person(UUID id, String name, String email, boolean suspended, long reportsAgainst) {}

    public record AdminReport(UUID id, String tenant, Instant createdAt, ReportReason reason, String details,
                              UUID groupId, Person reporter, Person reported, String status) {}

    public record Note(String note) {}

    public record SuspendRequest(String reason) {}

    private final AdminToken admin;
    private final UserReportRepository reports;
    private final UserRepository users;
    private final TenantRepository tenants;
    private final SuspensionService suspensions;
    private final Clock clock;

    public SafetyAdminController(AdminToken admin, UserReportRepository reports, UserRepository users,
                                 TenantRepository tenants, SuspensionService suspensions, Clock clock) {
        this.admin = admin;
        this.reports = reports;
        this.users = users;
        this.tenants = tenants;
        this.suspensions = suspensions;
        this.clock = clock;
    }

    /** Open reports, oldest first; {@code ?tenant=<slug>} for one organization. */
    @GetMapping("/api/v1/admin/reports")
    @Transactional(readOnly = true)
    public List<AdminReport> open(@RequestHeader(value = AdminToken.HEADER, required = false) String token,
                                  @RequestParam(required = false) String tenant) {
        admin.require(token);
        List<UserReport> open = tenant == null
                ? reports.findByStatusOrderByCreatedAtAsc(UserReport.Status.OPEN)
                : reports.findByTenantIdAndStatusOrderByCreatedAtAsc(
                        tenants.findBySlug(tenant).orElseThrow(() -> new NotFoundException("Tenant " + tenant + " not found")).getId(),
                        UserReport.Status.OPEN);
        Set<UUID> ids = new HashSet<>();
        open.forEach(r -> { ids.add(r.getReporterId()); ids.add(r.getReportedId()); });
        Map<UUID, AppUser> byId = users.findByIdIn(ids).stream().collect(Collectors.toMap(AppUser::getId, Function.identity()));
        Map<UUID, String> slugs = tenants.findAllById(open.stream().map(UserReport::getTenantId).distinct().toList()).stream()
                .collect(Collectors.toMap(Tenant::getId, Tenant::getSlug));
        return open.stream().map(r -> new AdminReport(r.getId(), slugs.get(r.getTenantId()), r.getCreatedAt(), r.getReason(),
                r.getDetails(), r.getGroupId(), person(byId.get(r.getReporterId())), person(byId.get(r.getReportedId())),
                r.getStatus().name())).toList();
    }

    @PostMapping("/api/v1/admin/reports/{id}/dismiss")
    @Transactional
    public AdminReport dismiss(@RequestHeader(value = AdminToken.HEADER, required = false) String token,
                               @PathVariable UUID id, @RequestBody(required = false) Note note) {
        admin.require(token);
        UserReport r = reports.findById(id).orElseThrow(() -> new NotFoundException("Report " + id + " not found"));
        r.resolve(UserReport.Status.DISMISSED, note == null ? null : note.note(), clock.instant());
        return new AdminReport(r.getId(), null, r.getCreatedAt(), r.getReason(), r.getDetails(), r.getGroupId(),
                person(users.findById(r.getReporterId()).orElse(null)), person(users.findById(r.getReportedId()).orElse(null)),
                r.getStatus().name());
    }

    /** Suspends the user and closes their open reports as ACTIONED. */
    @PostMapping("/api/v1/admin/users/{id}/suspend")
    @Transactional
    public Person suspend(@RequestHeader(value = AdminToken.HEADER, required = false) String token,
                          @PathVariable UUID id, @RequestBody(required = false) SuspendRequest req) {
        admin.require(token);
        String reason = req == null || req.reason() == null || req.reason().isBlank() ? "Suspended by admin" : req.reason().strip();
        suspensions.suspend(id, reason);
        reports.resolveAllOpen(id, UserReport.Status.ACTIONED, clock.instant(), reason);
        return person(users.findById(id).orElseThrow());
    }

    /**
     * Lifts a suspension and dismisses the open reports behind it: otherwise the very next report
     * would find the old ones still open and suspend again automatically.
     */
    @PostMapping("/api/v1/admin/users/{id}/unsuspend")
    @Transactional
    public Person unsuspend(@RequestHeader(value = AdminToken.HEADER, required = false) String token,
                            @PathVariable UUID id, @RequestBody(required = false) Note note) {
        admin.require(token);
        suspensions.unsuspend(id);
        reports.resolveAllOpen(id, UserReport.Status.DISMISSED, clock.instant(),
                note == null || note.note() == null ? "Reviewed: suspension lifted" : note.note());
        return person(users.findById(id).orElseThrow());
    }

    private Person person(AppUser u) {
        if (u == null) return null;
        return new Person(u.getId(), u.getDisplayName(), u.getEmail(), u.isSuspended(), reports.countByReportedId(u.getId()));
    }
}
