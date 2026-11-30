package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/**
 * Derives the stable pseudonym (e.g. {@code p-5d9e1b}) sent to Team 4 instead of a real
 * identity, per docs/API_CONTRACTS.md section 5.1. The alias is HMAC-SHA256 of the user's
 * OIDC subject (or internal id as a fallback) keyed with a secret that is never shared
 * with Team 4 and never stored alongside the outbox event.
 */
@Service
public class UserAliasService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int ALIAS_HEX_LENGTH = 6;

    private final SecretKeySpec key;

    public UserAliasService(@Value("${integrations.user-alias.secret}") String secret) {
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
    }

    public String aliasFor(User user) {
        String subject = (user.getExternalSubject() != null && !user.getExternalSubject().isBlank())
                ? user.getExternalSubject()
                : user.getId().toString();
        return "p-" + hmacHex(subject).substring(0, ALIAS_HEX_LENGTH);
    }

    private String hmacHex(String value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(key);
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Неуспешно генериране на псевдоним за Екип 4.", e);
        }
    }
}
