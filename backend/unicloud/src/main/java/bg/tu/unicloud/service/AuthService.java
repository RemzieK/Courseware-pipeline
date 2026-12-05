
package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.AuthTokenRequest;
import bg.tu.unicloud.dto.AuthTokenResponse;
import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.JwtTokenService;
import bg.tu.unicloud.security.UserClaimService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final JwtTokenService jwtTokenService;
    private final UserClaimService userClaimService;

    public AuthTokenResponse issueToken(AuthTokenRequest request) {
        String username = request.getUsername() != null ? request.getUsername().trim() : "test-user";
        String role = request.getRole() != null ? request.getRole().trim().toUpperCase() : null;
        String sub = request.getSub() != null ? request.getSub().trim() : null;
        List<Long> courses = request.getCourses();

        // Preset profiles support
        if ("student1".equalsIgnoreCase(username)) {
            role = role != null ? role : "STUDENT";
            sub = sub != null ? sub : "usr-student-1";

            // Запазваме подадените записвания и добавяме
            // двата курса, предназначени за тестовия профил.
            Set<Long> student1Courses = new LinkedHashSet<>(
                    courses != null ? courses : List.of(101L, 205L, 306L)
            );
            student1Courses.addAll(List.of(1001L, 102L));
            courses = new ArrayList<>(student1Courses);

        } else if ("student2".equalsIgnoreCase(username)) {
            role = role != null ? role : "STUDENT";
            sub = sub != null ? sub : "usr-student-2";
            courses = courses != null ? courses : List.of(101L);

        } else if ("teacher1".equalsIgnoreCase(username)) {
            role = role != null ? role : "TEACHER";
            sub = sub != null ? sub : "usr-teacher-1";
            courses = courses != null ? courses : List.of(101L);

        } else if ("teacher2".equalsIgnoreCase(username)) {
            role = role != null ? role : "TEACHER";
            sub = sub != null ? sub : "usr-teacher-2";
            courses = courses != null ? courses : List.of(205L);

        } else if ("admin1".equalsIgnoreCase(username)) {
            role = role != null ? role : "ADMIN";
            sub = sub != null ? sub : "usr-admin-1";
            courses = courses != null ? courses : List.of();

        } else if ("dean1".equalsIgnoreCase(username)) {
            role = role != null ? role : "DEAN";
            sub = sub != null ? sub : "usr-dean-1";
            courses = courses != null ? courses : List.of();

        } else if ("inspector1".equalsIgnoreCase(username)) {
            role = role != null ? role : "INSPECTOR";
            sub = sub != null ? sub : "usr-inspector-1";
            courses = courses != null ? courses : List.of();

        } else if ("service-judge".equalsIgnoreCase(username)) {
            role = role != null ? role : "SERVICE";
            sub = sub != null ? sub : "usr-service-judge";
            courses = courses != null ? courses : List.of();

        } else {
            // Generic fallback
            if (role == null) role = "STUDENT";
            if (sub == null) sub = "usr-" + username;
            if (courses == null) courses = List.of();
        }

        if ("PROCESSOR".equals(role)) {
            throw new AccessForbiddenException("Роля PROCESSOR не може да се издава чрез тестовия endpoint.");
        }

        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", sub);
        claims.put("role", role);
        claims.put("courses", courses);

        // Map and synchronize user in DB (also validates the role!)
        AuthenticatedUser user = userClaimService.mapAndSynchronizeUser(claims);

        long durationSeconds = 1800; // 30 minutes
        String token = jwtTokenService.createToken(
                user.getExternalSubject(),
                user.getRole().name(),
                courses,
                durationSeconds
        );

        return AuthTokenResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(durationSeconds)
                .userId(user.getId())
                .email(user.getEmail())
                .role(user.getRole().name())
                .expiresAt(Instant.now().plusSeconds(durationSeconds))
                .build();
    }
}
