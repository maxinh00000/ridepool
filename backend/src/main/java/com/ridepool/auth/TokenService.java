package com.ridepool.auth;

import com.ridepool.user.AppUser;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues short-lived JWT access tokens and long-lived rotating refresh tokens.
 *
 * <p>Refresh tokens rotate on every use. If an already-rotated token is presented again, it was
 * probably stolen, so every refresh token of that user is revoked (reuse detection).
 */
@Service
public class TokenService {

    public static final String CLAIM_TENANT = "tid";
    public static final String ISSUER = "ridepool";

    public record Tokens(String accessToken, long expiresInSeconds, String refreshToken) {}

    /** Mapped to HTTP 401. */
    public static class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException() { super("Invalid or expired refresh token"); }
    }

    private final JwtEncoder encoder;
    private final RefreshTokenRepository refreshTokens;
    private final AuthProperties props;
    private final Clock clock;

    public TokenService(JwtEncoder encoder, RefreshTokenRepository refreshTokens, AuthProperties props, Clock clock) {
        this.encoder = encoder;
        this.refreshTokens = refreshTokens;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public Tokens issue(AppUser user) {
        return issue(user.getId(), user.getTenantId());
    }

    /** Commits even when it throws, so a reuse-triggered revocation is not rolled back. */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public Tokens refresh(String presented) {
        Instant now = clock.instant();
        RefreshToken current = refreshTokens.findByHashForUpdate(Crypto.sha256Hex(presented))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (current.getRevokedAt() != null) {
            refreshTokens.revokeAllForUser(current.getUserId(), now); // reuse detected
            throw new InvalidRefreshTokenException();
        }
        if (!current.isActive(now)) throw new InvalidRefreshTokenException();

        Issued next = issueInternal(current.getUserId(), current.getTenantId());
        current.revoke(now, next.refreshTokenId());
        return next.tokens();
    }

    @Transactional
    public void revoke(String presented) {
        refreshTokens.findByHashForUpdate(Crypto.sha256Hex(presented))
                .ifPresent(t -> t.revoke(clock.instant(), null));
    }

    private record Issued(Tokens tokens, UUID refreshTokenId) {}

    private Tokens issue(UUID userId, UUID tenantId) {
        return issueInternal(userId, tenantId).tokens();
    }

    private Issued issueInternal(UUID userId, UUID tenantId) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(userId.toString())
                .claim(CLAIM_TENANT, tenantId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(props.accessTokenTtl()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String access = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();

        String refresh = Crypto.randomToken(32);
        RefreshToken row = refreshTokens.save(
                new RefreshToken(userId, tenantId, Crypto.sha256Hex(refresh), now, now.plus(props.refreshTokenTtl())));
        return new Issued(new Tokens(access, props.accessTokenTtl().toSeconds(), refresh), row.getId());
    }
}
