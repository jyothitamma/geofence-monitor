package dev.geofence.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Stateless bearer tokens (JWT, HS256). The signing secret is supplied at deploy time and shared
 * by both instances, so a token issued by one instance is accepted by the other; no session
 * state is kept in an instance.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecretKey jwtKey(@Value("${geofence.jwt-secret}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    }

    /**
     * Metrics and actuator endpoints on the management port (8081) only. That port is not published
     * and not proxied by the load balancer; it is reachable only from inside the environment
     * (docker compose exec backend-1 curl localhost:8081/actuator/prometheus), so it needs no token.
     */
    @Bean
    @Order(1)
    SecurityFilterChain management(HttpSecurity http, @Value("${management.server.port:8081}") int port) throws Exception {
        http.securityMatcher(request -> request.getLocalPort() == port)
            .authorizeHttpRequests(a -> a.anyRequest().permitAll())
            .csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain api(HttpSecurity http, ObjectMapper mapper) throws Exception {
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("role");
        roles.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);

        http.csrf(c -> c.disable())   // bearer tokens only, no cookies: CSRF does not apply
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                // the request was already authorised when it started; SSE continues on an async dispatch
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers(HttpMethod.GET, "/health").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                .requestMatchers("/error").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/reports/batch").hasRole("INGEST")
                .requestMatchers(HttpMethod.GET, "/api/v1/stats").authenticated()
                .requestMatchers("/api/v1/rejections/**").hasRole("SUPERVISOR")
                .requestMatchers("/api/v1/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o
                .jwt(j -> j.jwtAuthenticationConverter(converter))
                .authenticationEntryPoint((req, res, ex) ->
                        problem(res, mapper, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "a valid bearer token is required", req.getRequestURI()))
                .accessDeniedHandler((req, res, ex) ->
                        problem(res, mapper, HttpStatus.FORBIDDEN, "FORBIDDEN", "your role may not call this endpoint", req.getRequestURI())))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) ->
                        problem(res, mapper, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "a valid bearer token is required", req.getRequestURI()))
                .accessDeniedHandler((req, res, ex) ->
                        problem(res, mapper, HttpStatus.FORBIDDEN, "FORBIDDEN", "your role may not call this endpoint", req.getRequestURI())));
        return http.build();
    }

    static void problem(HttpServletResponse res, ObjectMapper mapper, HttpStatus status, String code,
                        String detail, String instance) throws IOException {
        ProblemDetail p = ProblemHandler.problem(status, code, detail, instance);
        res.setStatus(status.value());
        res.setContentType("application/problem+json");
        mapper.writeValue(res.getOutputStream(), p);
    }
}
