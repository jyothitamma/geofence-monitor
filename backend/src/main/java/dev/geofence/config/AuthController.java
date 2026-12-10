package dev.geofence.config;

import dev.geofence.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@RestController
public class AuthController {

    public record LoginRequest(String username, String password) {}
    public record LoginUser(String username, String role) {}
    public record LoginResponse(String accessToken, String tokenType, long expiresInSec, LoginUser user) {}

    private final UserDirectory users;
    private final JwtEncoder encoder;
    private final Clock clock;
    private final Duration ttl;

    public AuthController(UserDirectory users, JwtEncoder encoder, Clock clock,
                          @Value("${geofence.token-ttl:PT8H}") Duration ttl) {
        this.users = users;
        this.encoder = encoder;
        this.clock = clock;
        this.ttl = ttl;
    }

    @PostMapping("/api/v1/auth/login")
    public LoginResponse login(@RequestBody LoginRequest body) {
        if (body == null) throw ApiException.validation("username and password are required");
        UserDirectory.User user = users.authenticate(body.username(), body.password())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                        "unknown username or wrong password"));
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(user.username())
                .claim("role", user.role().name())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new LoginResponse(token, "Bearer", ttl.toSeconds(),
                new LoginUser(user.username(), user.role().name()));
    }
}
