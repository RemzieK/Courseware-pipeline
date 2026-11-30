package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserAliasServiceTest {

    private UserAliasService aliasService;

    @BeforeEach
    void setUp() {
        aliasService = new UserAliasService("unit-test-secret-32-bytes-minimum!!");
    }

    private User studentWithSubject(String subject) {
        return User.builder()
                .id(UUID.randomUUID())
                .externalSubject(subject)
                .email("student@tu-sofia.bg")
                .fullName("Test Student")
                .role(Role.STUDENT)
                .build();
    }

    @Test
    void sameSubjectAlwaysProducesTheSameAlias() {
        User user = studentWithSubject("usr-student-stable-1");

        String first = aliasService.aliasFor(user);
        String second = aliasService.aliasFor(user);

        assertThat(first).isEqualTo(second);
    }

    @Test
    void aliasHasTheDocumentedFormat() {
        User user = studentWithSubject("usr-student-format-check");

        String alias = aliasService.aliasFor(user);

        assertThat(alias).matches("p-[0-9a-f]{6}");
    }

    @Test
    void differentSubjectsProduceDifferentAliases() {
        String aliasA = aliasService.aliasFor(studentWithSubject("usr-student-a"));
        String aliasB = aliasService.aliasFor(studentWithSubject("usr-student-b"));

        assertThat(aliasA).isNotEqualTo(aliasB);
    }

    @Test
    void aliasNeverContainsTheRawSubjectOrId() {
        User user = studentWithSubject("usr-super-secret-subject-12345");

        String alias = aliasService.aliasFor(user);

        assertThat(alias)
                .doesNotContain("usr-super-secret-subject-12345")
                .doesNotContain(user.getId().toString());
    }

    @Test
    void fallsBackToInternalIdWhenExternalSubjectIsMissing() {
        User user = User.builder()
                .id(UUID.randomUUID())
                .email("noexternal@tu-sofia.bg")
                .fullName("No External Subject")
                .role(Role.STUDENT)
                .build();

        String alias = aliasService.aliasFor(user);

        assertThat(alias).matches("p-[0-9a-f]{6}");
    }
}
