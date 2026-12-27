package bg.tu.unicloud.security;

import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.model.AuditAction;
import bg.tu.unicloud.model.AuditEntityType;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.service.AuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserClaimService {

    private final UserRepository userRepository;
    private final AuditService auditService;

    /**
     * Maps and validates identity claims, synchronizing the user by external subject.
     * Personal profile fields from the token are intentionally ignored.
     */
    @Transactional
    public AuthenticatedUser mapAndSynchronizeUser(Map<String, Object> claims) {
        String sub = extractString(claims, "sub");
        if (sub == null || sub.isBlank()) {
            throw new AccessForbiddenException("Липсва задължително твърдение 'sub' в токена.");
        }

        Role role = resolveAndValidateRole(claims.get("role"));

        List<Long> courses = extractCourses(claims.get("courses"));

        User user = findOrCreateUser(sub, role);

        if (!user.isActive()) {
            throw new AccessForbiddenException("Потребителският акаунт е деактивиран.");
        }

        return AuthenticatedUser.builder()
                .id(user.getId())
                .externalSubject(user.getExternalSubject())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .role(user.getRole())
                .courses(courses)
                .build();
    }

    public Role resolveAndValidateRole(Object roleClaim) {
        if (roleClaim == null) {
            throw new AccessForbiddenException("Липсва твърдение за роля (role). Достъпът се отказва.");
        }

        String roleStr = roleClaim.toString().trim().toUpperCase();
        try {
            Role role = Role.valueOf(roleStr);
            if (role != Role.STUDENT && role != Role.TEACHER && role != Role.ADMIN
                    && role != Role.DEAN && role != Role.INSPECTOR && role != Role.SERVICE
                    && role != Role.PROCESSOR) {
                throw new AccessForbiddenException("Неподдържана роля в системата: " + roleStr);
            }
            return role;
        } catch (IllegalArgumentException e) {
            log.warn("Rejected unsupported role: {}", roleStr);
            throw new AccessForbiddenException("Неподдържана или невалидна потребителска роля: " + roleStr);
        }
    }

    private User findOrCreateUser(String sub, Role role) {
        Optional<User> bySubject = userRepository.findByExternalSubject(sub);
        if (bySubject.isPresent()) {
            User existing = bySubject.get();
            if (existing.getRole() != role) {
                Role oldRole = existing.getRole();
                existing.setRole(role);
                User saved = userRepository.save(existing);
                auditService.append(sub, role.name(), AuditAction.ROLE_CHANGED,
                        AuditEntityType.USER, saved.getId().toString(),
                        Map.of("oldRole", oldRole.name(), "newRole", role.name()), null);
                return saved;
            }
            return existing;
        }

        User newUser = User.builder()
                .externalSubject(sub)
                .role(role)
                .active(true)
                .build();

        return userRepository.save(newUser);
    }

    private String extractString(Map<String, Object> claims, String key) {
        Object val = claims.get(key);
        return val != null ? val.toString().trim() : null;
    }

    @SuppressWarnings("unchecked")
    private List<Long> extractCourses(Object coursesClaim) {
        if (coursesClaim == null) {
            return Collections.emptyList();
        }
        if (coursesClaim instanceof List<?> list) {
            return list.stream()
                    .map(item -> {
                        if (item instanceof Number number) {
                            return number.longValue();
                        }
                        try {
                            return Long.parseLong(item.toString());
                        } catch (NumberFormatException e) {
                            return null;
                        }
                    })
                    .filter(item -> item != null)
                    .toList();
        }
        return Collections.emptyList();
    }
}
