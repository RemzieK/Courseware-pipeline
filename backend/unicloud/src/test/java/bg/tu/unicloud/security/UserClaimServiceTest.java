package bg.tu.unicloud.security;

import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserClaimServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private AuditService auditService;

    private UserClaimService userClaimService;

    @BeforeEach
    void setUp() {
        userClaimService = new UserClaimService(userRepository, auditService);
    }

    @Test
    @DisplayName("Successfully maps claims for STUDENT")
    void testMapStudentClaims() {
        Map<String, Object> claims = Map.of(
                "sub", "usr-student-1",
                "email", "student1@tu-sofia.bg",
                "name", "Студент Тест",
                "role", "STUDENT",
                "courses", List.of(101L, 205L)
        );

        User user = User.builder()
                .id(UUID.randomUUID())
                .externalSubject("usr-student-1")
                .email("student1@tu-sofia.bg")
                .fullName("Студент Тест")
                .role(Role.STUDENT)
                .active(true)
                .build();

        when(userRepository.findByExternalSubject("usr-student-1")).thenReturn(Optional.of(user));

        AuthenticatedUser result = userClaimService.mapAndSynchronizeUser(claims);

        assertThat(result).isNotNull();
        assertThat(result.getRole()).isEqualTo(Role.STUDENT);
        assertThat(result.getEmail()).isEqualTo("student1@tu-sofia.bg");
        assertThat(result.getCourses()).containsExactly(101L, 205L);
    }

    @Test
    @DisplayName("Ignores email and name claims when creating a user")
    void testProfileClaimsAreNotPersisted() {
        Map<String, Object> claims = Map.of(
                "sub", "usr-private-profile",
                "email", "private@example.test",
                "name", "Private Name",
                "role", "STUDENT"
        );
        when(userRepository.findByExternalSubject("usr-private-profile")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthenticatedUser result = userClaimService.mapAndSynchronizeUser(claims);

        assertThat(result.getExternalSubject()).isEqualTo("usr-private-profile");
        assertThat(result.getEmail()).isNull();
        assertThat(result.getFullName()).isNull();
        verify(userRepository, never()).findByEmail(anyString());
        verify(userRepository).save(argThat(user ->
                user.getEmail() == null && user.getFullName() == null));
    }

    @Test
    @DisplayName("Does not overwrite stored profile fields from token claims")
    void testProfileClaimsDoNotOverwriteStoredUser() {
        User user = User.builder()
                .id(UUID.randomUUID())
                .externalSubject("usr-existing")
                .email("stored@example.test")
                .fullName("Stored Name")
                .role(Role.STUDENT)
                .active(true)
                .build();
        when(userRepository.findByExternalSubject("usr-existing")).thenReturn(Optional.of(user));

        AuthenticatedUser result = userClaimService.mapAndSynchronizeUser(Map.of(
                "sub", "usr-existing",
                "email", "token@example.test",
                "name", "Token Name",
                "role", "STUDENT"
        ));

        assertThat(result.getEmail()).isEqualTo("stored@example.test");
        assertThat(result.getFullName()).isEqualTo("Stored Name");
        verify(userRepository, never()).save(any(User.class));
        verify(userRepository, never()).findByEmail(anyString());
    }

    @Test
    @DisplayName("Rejects missing role claim")
    void testMissingRole() {
        Map<String, Object> claims = Map.of(
                "sub", "usr-1",
                "email", "user@tu-sofia.bg"
        );

        assertThatThrownBy(() -> userClaimService.mapAndSynchronizeUser(claims))
                .isInstanceOf(AccessForbiddenException.class)
                .hasMessageContaining("роля");
    }

    @Test
    @DisplayName("Successfully maps DEAN and INSPECTOR claims")
    void testDeanAndInspectorRoles() {
        assertThat(userClaimService.resolveAndValidateRole("DEAN")).isEqualTo(Role.DEAN);
        assertThat(userClaimService.resolveAndValidateRole("INSPECTOR")).isEqualTo(Role.INSPECTOR);
    }

    @Test
    @DisplayName("Rejects missing sub claim")
    void testMissingSub() {
        Map<String, Object> claims = Map.of(
                "email", "user@tu-sofia.bg",
                "role", "STUDENT"
        );

        assertThatThrownBy(() -> userClaimService.mapAndSynchronizeUser(claims))
                .isInstanceOf(AccessForbiddenException.class)
                .hasMessageContaining("sub");
    }

    @Test
    @DisplayName("Rejects inactive user account")
    void testInactiveUser() {
        Map<String, Object> claims = Map.of(
                "sub", "usr-inactive",
                "email", "inactive@tu-sofia.bg",
                "role", "STUDENT"
        );

        User inactiveUser = User.builder()
                .id(UUID.randomUUID())
                .externalSubject("usr-inactive")
                .email("inactive@tu-sofia.bg")
                .fullName("Inactive User")
                .role(Role.STUDENT)
                .active(false)
                .build();

        when(userRepository.findByExternalSubject("usr-inactive")).thenReturn(Optional.of(inactiveUser));

        assertThatThrownBy(() -> userClaimService.mapAndSynchronizeUser(claims))
                .isInstanceOf(AccessForbiddenException.class)
                .hasMessageContaining("деактивиран");
    }
}
