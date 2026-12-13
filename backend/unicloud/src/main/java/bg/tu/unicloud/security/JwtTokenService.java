package bg.tu.unicloud.security;

import bg.tu.unicloud.integration.Team1ResilienceService;
import bg.tu.unicloud.observability.PartnerMetrics;
import bg.tu.unicloud.observability.TraceHeaderPropagator;
import bg.tu.unicloud.observability.TracingResourceRetriever;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jose.jwk.source.DefaultJWKSetCache;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class JwtTokenService {

    private static final Duration MAX_ENROLLMENT_SNAPSHOT_AGE = Duration.ofMinutes(30);
    private final String issuer;
    private final String audience;
    private final byte[] sharedSecret;
    private final DefaultJWTProcessor<SecurityContext> team1JwtProcessor;
    private final Team1ResilienceService team1ResilienceService;
    private final PartnerMetrics partnerMetrics;

    @Autowired
    public JwtTokenService(
            @Value("${unicloud.auth.issuer:https://auth.unicloud.tu-sofia.bg}") String issuer,
            @Value("${unicloud.auth.audience:unicloud-api}") String audience,
            @Value("${unicloud.auth.jwt-secret:unicloud-dev-jwt-super-secret-key-at-least-256-bits-long!}") String secret,
            @Value("${unicloud.auth.jwks-uri:https://auth.unicloud.tu-sofia.bg/protocol/openid-connect/certs}") String jwksUri,
            Team1ResilienceService team1ResilienceService,
            TraceHeaderPropagator traceHeaderPropagator,
            PartnerMetrics partnerMetrics) {
        this.issuer = issuer;
        this.audience = audience;
        this.team1ResilienceService = team1ResilienceService;
        this.partnerMetrics = partnerMetrics;
        try {
            // SHA-256 digest ensures 256 bits for HMAC-SHA256
            this.sharedSecret = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            this.team1JwtProcessor = createTeam1JwtProcessor(jwksUri, traceHeaderPropagator);
        } catch (NoSuchAlgorithmException | MalformedURLException e) {
            throw new IllegalStateException("Could not initialize JWT verification", e);
        }
    }

    public JwtTokenService(String issuer, String audience, String secret) {
        this(issuer, audience, secret,
                "https://auth.unicloud.tu-sofia.bg/protocol/openid-connect/certs",
                null, null, null);
    }

    public JwtTokenService(String issuer, String audience, String secret, String jwksUri) {
        this(issuer, audience, secret, jwksUri, null, null, null);
    }

    /**
     * Creates a signed JWT token with the standard claims.
     */
    public String createToken(String sub, String role, List<Long> courses, long durationSeconds) {
        if (durationSeconds <= 0 || durationSeconds > MAX_ENROLLMENT_SNAPSHOT_AGE.toSeconds()) {
            throw new IllegalArgumentException("JWT lifetime must be between 1 second and 30 minutes.");
        }

        try {
            Date now = new Date();
            Date expiry = new Date(now.getTime() + (durationSeconds * 1000));

            JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                    .issuer(issuer)
                    .audience(audience)
                    .subject(sub)
                    .claim("role", role)
                    .claim("courses", courses != null ? courses : List.of())
                    .issueTime(now)
                    .expirationTime(expiry);

            SignedJWT signedJWT = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), builder.build());
            signedJWT.sign(new MACSigner(sharedSecret));
            return signedJWT.serialize();
        } catch (Exception e) {
            log.error("Error creating JWT token", e);
            throw new RuntimeException("Error generating token", e);
        }
    }

    /**
     * Parses and validates a JWT token string, verifying signature and expiry.
     * Returns claims as a Map.
     */
    public Map<String, Object> parseAndValidateToken(String token) {
        try {
            SignedJWT signedJWT = SignedJWT.parse(token);
            JWTClaimsSet claimsSet = switch (signedJWT.getHeader().getAlgorithm().getName()) {
                case "HS256" -> {
                    if (!signedJWT.verify(new MACVerifier(sharedSecret))) {
                        log.warn("JWT signature verification failed");
                        yield null;
                    }
                    yield signedJWT.getJWTClaimsSet();
                }
                case "RS256" -> {
                    if (team1ResilienceService == null) {
                        yield team1JwtProcessor.process(signedJWT, null);
                    }
                    java.util.concurrent.Callable<JWTClaimsSet> verify = () -> team1ResilienceService.execute(() -> {
                        try {
                            return team1JwtProcessor.process(signedJWT, null);
                        } catch (Exception e) {
                            throw new RuntimeException("Team 1 JWKS verification failed", e);
                        }
                    });
                    yield partnerMetrics != null ? partnerMetrics.timed("team1", verify) : verify.call();
                }
                default -> {
                    log.warn("Rejected unsupported JWT signing algorithm");
                    yield null;
                }
            };

            if (claimsSet == null || !hasValidEnrollmentClaims(claimsSet)) {
                log.warn("JWT claims did not satisfy the configured identity contract");
                return null;
            }

            return claimsSet.getClaims();
        } catch (Exception e) {
            log.warn("Failed to parse JWT token: {}", e.getMessage());
            return null;
        }
    }

    private boolean hasValidEnrollmentClaims(JWTClaimsSet claims) {
        Date issuedAt = claims.getIssueTime();
        Date expiresAt = claims.getExpirationTime();
        Date now = new Date();
        Object role = claims.getClaim("role");
        Object courses = claims.getClaim("courses");

        if (!issuer.equals(claims.getIssuer())
                || claims.getAudience() == null
                || !claims.getAudience().contains(audience)
                || claims.getSubject() == null
                || claims.getSubject().isBlank()
                || issuedAt == null
                || expiresAt == null
                || issuedAt.after(new Date(now.getTime() + Duration.ofMinutes(1).toMillis()))
                || !expiresAt.after(now)
                || expiresAt.before(issuedAt)
                || Duration.between(issuedAt.toInstant(), expiresAt.toInstant())
                        .compareTo(MAX_ENROLLMENT_SNAPSHOT_AGE) > 0
                || !(role instanceof String roleValue) || roleValue.isBlank()
                || !(courses instanceof List<?> courseIds)) {
            return false;
        }

        return courseIds.stream().allMatch(courseId ->
                courseId instanceof Number number && number.longValue() > 0);
    }

    private static DefaultJWTProcessor<SecurityContext> createTeam1JwtProcessor(
            String jwksUri, TraceHeaderPropagator traceHeaderPropagator) throws MalformedURLException {
        URL url = new URL(jwksUri);
        String host = url.getHost();
        boolean localHttp = "http".equalsIgnoreCase(url.getProtocol())
                && ("localhost".equalsIgnoreCase(host)
                        || "127.0.0.1".equals(host)
                        || "::1".equals(host));
        if (!"https".equalsIgnoreCase(url.getProtocol()) && !localHttp) {
            throw new IllegalArgumentException("The Team 1 JWKS endpoint must use HTTPS.");
        }

        // UC-106: carries the request's traceparent to Team 1's JWKS endpoint so the fetch
        // shows up as a child span of the request that triggered it.
        com.nimbusds.jose.util.ResourceRetriever resourceRetriever = traceHeaderPropagator != null
                ? new TracingResourceRetriever(traceHeaderPropagator, 2_000, 2_000)
                : new DefaultResourceRetriever(2_000, 2_000, 1_000_000);

        JWKSource<SecurityContext> jwkSource = new RemoteJWKSet<>(
                url,
                resourceRetriever,
                // Refresh hourly, but retain the last-known key set for up to 24 hours.
                new DefaultJWKSetCache(24, 1, TimeUnit.HOURS));
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, jwkSource));
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(JOSEObjectType.JWT, null));
        return processor;
    }
}
