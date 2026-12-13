package bg.tu.unicloud.security;

import bg.tu.unicloud.integration.Team1ResilienceService;
import com.sun.net.httpserver.HttpServer;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JwtTokenServiceTest {

    @Test
    void issuedTokensDoNotContainEmailOrNameClaims() {
        JwtTokenService jwtTokenService = new JwtTokenService("issuer", "audience", "test-secret");

        String token = jwtTokenService.createToken("usr-1", "DEAN", List.of(), 1800);
        Map<String, Object> claims = jwtTokenService.parseAndValidateToken(token);

        assertThat(claims)
                .containsEntry("sub", "usr-1")
                .containsEntry("role", "DEAN")
                .doesNotContainKeys("email", "name");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> jwtTokenService.createToken("usr-1", "DEAN", List.of(), 1801));
    }

    @Test
    void acceptsTeam1TokenAndUsesCachedJwksWhenTeam1IsUnavailable() throws Exception {
        var signingKey = new RSAKeyGenerator(2048).keyID("team1-key").generate();
        HttpServer jwksServer = startJwksServer(signingKey);
        try {
            JwtTokenService jwtTokenService = new JwtTokenService(
                    "issuer", "audience", "test-secret", jwksUri(jwksServer));
            String token = createTeam1Token(signingKey, "audience", 1_800);

            assertThat(jwtTokenService.parseAndValidateToken(token))
                    .containsEntry("sub", "usr-team1-student")
                    .containsEntry("role", "STUDENT")
                    .containsEntry("courses", List.of(101L));

            jwksServer.stop(0);
            assertThat(jwtTokenService.parseAndValidateToken(token))
                    .containsEntry("sub", "usr-team1-student");
        } finally {
            jwksServer.stop(0);
        }
    }

    @Test
    void rejectsUntrustedKeysAndEnrollmentClaimsOlderThanTheAdrTtl() throws Exception {
        var trustedKey = new RSAKeyGenerator(2048).keyID("team1-key").generate();
        var untrustedKey = new RSAKeyGenerator(2048).keyID("attacker-key").generate();
        HttpServer jwksServer = startJwksServer(trustedKey);
        try {
            JwtTokenService jwtTokenService = new JwtTokenService(
                    "issuer", "audience", "test-secret", jwksUri(jwksServer));

            assertThat(jwtTokenService.parseAndValidateToken(
                    createTeam1Token(untrustedKey, "audience", 1_800))).isNull();
            assertThat(jwtTokenService.parseAndValidateToken(
                    createTeam1Token(trustedKey, "audience", 1_801))).isNull();
            assertThat(jwtTokenService.parseAndValidateToken(
                    createTeam1Token(trustedKey, "another-audience", 1_800))).isNull();
        } finally {
            jwksServer.stop(0);
        }
    }

    /**
     * UC-107: "нищо не замръзва" - a stalled Team 1 JWKS endpoint must not make an
     * authenticated request hang. With no cached key yet, {@link Team1ResilienceService}'s
     * timeout must cut the wait short (here: well under the 30s Team 1 is stalled, bounded
     * instead by the resilience timeout) rather than the request blocking for the full delay.
     */
    @Test
    void stalledTeam1JwksDoesNotFreezeTheRequestWhenNoKeyIsCachedYet() throws Exception {
        var signingKey = new RSAKeyGenerator(2048).keyID("team1-key").generate();
        // 2s is already >> the 300ms resilience timeout below - no need for the demo's full
        // 30s stall here, which would otherwise keep this JVM alive for the whole duration
        // (the plain HttpURLConnection read behind RemoteJWKSet doesn't actually unblock on
        // TimeLimiter's thread interrupt, so that background thread keeps sleeping regardless).
        HttpServer jwksServer = startJwksServer(signingKey, new AtomicReference<>(Duration.ofSeconds(2)));
        try {
            Team1ResilienceService resilienceService = newResilienceService(Duration.ofMillis(300));
            JwtTokenService jwtTokenService = new JwtTokenService(
                    "issuer", "audience", "test-secret", jwksUri(jwksServer), resilienceService, null, null);
            String token = createTeam1Token(signingKey, "audience", 1_800);

            Instant start = Instant.now();
            Map<String, Object> claims = jwtTokenService.parseAndValidateToken(token);
            Duration elapsed = Duration.between(start, Instant.now());

            // No cached key exists yet, so the call cannot succeed - but it must fail FAST
            // (bounded by the resilience timeout), not after the full stall.
            assertThat(claims).isNull();
            assertThat(elapsed).isLessThan(Duration.ofSeconds(1));
        } finally {
            jwksServer.stop(0);
            resilienceServiceToShutdown.shutdown();
        }
    }

    /**
     * UC-107: once a key is cached (docs/ADR-001-availability.md §3 - "работи нормално, до
     * изтичане на токена"), a stalled Team 1 must not even delay the response - the cached
     * JWKS answers immediately, same as without any resilience wrapper at all.
     */
    @Test
    void stalledTeam1JwksDoesNotDelayRequestsOnceAKeyIsCached() throws Exception {
        var signingKey = new RSAKeyGenerator(2048).keyID("team1-key").generate();
        AtomicReference<Duration> delay = new AtomicReference<>(Duration.ZERO);
        HttpServer jwksServer = startJwksServer(signingKey, delay);
        try {
            Team1ResilienceService resilienceService = newResilienceService(Duration.ofMillis(300));
            JwtTokenService jwtTokenService = new JwtTokenService(
                    "issuer", "audience", "test-secret", jwksUri(jwksServer), resilienceService, null, null);
            String token = createTeam1Token(signingKey, "audience", 1_800);

            // Warm the cache while Team 1 is healthy.
            assertThat(jwtTokenService.parseAndValidateToken(token)).containsEntry("sub", "usr-team1-student");

            // Team 1 stalls - but on the SAME endpoint, so the cached key is still what matters.
            delay.set(Duration.ofSeconds(2));

            Instant start = Instant.now();
            Map<String, Object> claims = jwtTokenService.parseAndValidateToken(token);
            Duration elapsed = Duration.between(start, Instant.now());

            assertThat(claims).containsEntry("sub", "usr-team1-student");
            assertThat(elapsed).isLessThan(Duration.ofSeconds(1));
        } finally {
            jwksServer.stop(0);
            resilienceServiceToShutdown.shutdown();
        }
    }

    private Team1ResilienceService resilienceServiceToShutdown;

    private Team1ResilienceService newResilienceService(Duration timeout) {
        resilienceServiceToShutdown = new Team1ResilienceService(
                new SimpleMeterRegistry(),
                timeout,
                20,
                50,
                50,
                Duration.ofMillis(100),
                Duration.ofSeconds(30),
                3,
                4);
        return resilienceServiceToShutdown;
    }

    private static HttpServer startJwksServer(com.nimbusds.jose.jwk.RSAKey key) throws Exception {
        return startJwksServer(key, new AtomicReference<>(Duration.ZERO));
    }

    /** {@code delay} is read fresh per request, so a test can stall Team 1 mid-run. */
    private static HttpServer startJwksServer(com.nimbusds.jose.jwk.RSAKey key, AtomicReference<Duration> delay)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] response = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/jwks", exchange -> {
            Duration currentDelay = delay.get();
            if (!currentDelay.isZero()) {
                try {
                    Thread.sleep(currentDelay.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var body = exchange.getResponseBody()) {
                body.write(response);
            }
        });
        server.start();
        return server;
    }

    private static String jwksUri(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks";
    }

    private static String createTeam1Token(
            com.nimbusds.jose.jwk.RSAKey signingKey, String audience, long lifetimeSeconds) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("issuer")
                .audience(audience)
                .subject("usr-team1-student")
                .claim("role", "STUDENT")
                .claim("courses", List.of(101L))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(lifetimeSeconds)))
                .build();
        SignedJWT token = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID(signingKey.getKeyID())
                        .type(JOSEObjectType.JWT)
                        .build(),
                claims);
        token.sign(new RSASSASigner(signingKey));
        return token.serialize();
    }
}
