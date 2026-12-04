package bg.tu.unicloud.security;

import com.sun.net.httpserver.HttpServer;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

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

    private static HttpServer startJwksServer(com.nimbusds.jose.jwk.RSAKey key) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] response = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/jwks", exchange -> {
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
