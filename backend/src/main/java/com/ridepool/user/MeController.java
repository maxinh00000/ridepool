package com.ridepool.user;

import com.ridepool.auth.AuthController.UserView;
import com.ridepool.common.NotFoundException;
import com.ridepool.common.TenantContext;
import com.ridepool.fare.UpiLink;
import jakarta.validation.constraints.Size;
import java.util.regex.Pattern;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's own profile. Phone and UPI ID are shared with co-riders only once a group
 * is LOCKED (phone) or BOOKED (the payer's UPI ID), never in search or suggestions.
 */
@RestController
public class MeController {

    /** Indian mobile numbers with an optional +91, spaces allowed: "+91 98000 00001", "9800000001". */
    static final Pattern PHONE = Pattern.compile("^(\\+91[ -]?)?[6-9][0-9]{4}[ -]?[0-9]{5}$");

    /** Fields left out (null) are unchanged; an empty string clears phone or UPI ID. */
    public record UpdateProfile(@Size(max = 60) String displayName, @Size(max = 20) String phone, @Size(max = 320) String upiId,
                                Boolean emailNotifications) {}

    private final UserRepository users;

    public MeController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/api/v1/me")
    @Transactional(readOnly = true)
    public UserView me() {
        return UserView.of(current());
    }

    @PatchMapping("/api/v1/me")
    @Transactional
    public UserView update(@RequestBody UpdateProfile req) {
        AppUser me = current();
        if (req.displayName() != null) {
            String name = req.displayName().strip();
            if (name.isEmpty()) throw new IllegalArgumentException("Name cannot be empty");
            me.setDisplayName(name);
        }
        if (req.phone() != null) {
            String phone = req.phone().strip();
            if (!phone.isEmpty() && !PHONE.matcher(phone).matches()) {
                throw new IllegalArgumentException("Enter a 10-digit Indian mobile number, e.g. +91 98000 00001");
            }
            me.setPhone(phone.isEmpty() ? null : phone);
        }
        if (req.upiId() != null) {
            String upi = req.upiId().strip();
            if (!upi.isEmpty() && !UpiLink.isValidUpiId(upi)) {
                throw new IllegalArgumentException("Enter a UPI ID like yourname@okaxis or 9800000001@ybl");
            }
            me.setUpiId(upi.isEmpty() ? null : upi);
        }
        if (req.emailNotifications() != null) {
            me.setEmailNotifications(req.emailNotifications());
        }
        return UserView.of(me);
    }

    private AppUser current() {
        return users.findByIdAndTenantId(TenantContext.userId(), TenantContext.tenantId())
                .orElseThrow(() -> new NotFoundException("User not found"));
    }
}
