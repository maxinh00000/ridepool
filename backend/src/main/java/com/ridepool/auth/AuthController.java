package com.ridepool.auth;

import com.ridepool.common.ForbiddenException;
import com.ridepool.auth.TokenService.Tokens;
import com.ridepool.common.TenantContext;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {

    public record OtpRequest(@NotBlank String email) {}
    public record OtpVerifyRequest(@NotBlank String email, @NotBlank String code, @Size(max = 60) String displayName) {}
    public record RefreshRequest(@NotBlank String refreshToken) {}
    public record UserView(UUID id, UUID tenantId, String email, String displayName, String phone, String upiId,
                           boolean emailNotifications) {
        public static UserView of(AppUser u) {
            return new UserView(u.getId(), u.getTenantId(), u.getEmail(), u.getDisplayName(), u.getPhone(), u.getUpiId(),
                    u.isEmailNotifications());
        }
    }
    public record SignInResponse(String accessToken, long expiresIn, String refreshToken, UserView user) {}

    private final OtpService otp;
    private final TokenService tokens;
    private final UserRepository users;

    public AuthController(OtpService otp, TokenService tokens, UserRepository users) {
        this.otp = otp;
        this.tokens = tokens;
        this.users = users;
    }

    @PostMapping("/api/v1/auth/otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestCode(@Valid @RequestBody OtpRequest req) {
        otp.request(req.email());
    }

    /**
     * Verifies the code, creates the user on first sign-in, and returns tokens.
     *
     * <p>Deliberately NOT one transaction: otp.verify must commit a failed attempt on its own even
     * though it throws. Wrapping it in an outer transaction would roll that count back.
     */
    @PostMapping("/api/v1/auth/otp/verify")
    public SignInResponse verify(@Valid @RequestBody OtpVerifyRequest req) {
        OtpService.Verified v = otp.verify(req.email(), req.code());
        AppUser user = users.findByTenantIdAndEmail(v.tenantId(), v.email())
                .orElseGet(() -> users.save(new AppUser(v.tenantId(), v.email(), displayName(req.displayName(), v.email()))));
        if (user.isSuspended()) {
            throw new ForbiddenException("Your account is suspended. Contact your organization's RidePool admin.");
        }
        Tokens t = tokens.issue(user);
        return new SignInResponse(t.accessToken(), t.expiresInSeconds(), t.refreshToken(), UserView.of(user));
    }

    @PostMapping("/api/v1/auth/refresh")
    public Tokens refresh(@Valid @RequestBody RefreshRequest req) {
        return tokens.refresh(req.refreshToken());
    }

    @PostMapping("/api/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest req) {
        tokens.revoke(req.refreshToken());
    }

    private static String displayName(String requested, String email) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        String local = email.substring(0, email.indexOf('@'));
        return local.isEmpty() ? "Member" : Character.toUpperCase(local.charAt(0)) + local.substring(1);
    }
}
