package bg.tu.unicloud.security;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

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
    }
}
