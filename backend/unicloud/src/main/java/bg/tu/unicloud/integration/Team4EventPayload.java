package bg.tu.unicloud.integration;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.UUID;

/**
 * Wire format for events sent to Team 4, matching docs/API_CONTRACTS.md section 5.1 exactly
 * (field names and presence). {@code userId} is a pseudonym (see {@link UserAliasService}),
 * never a name, email or OIDC subject.
 */
@Value
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class Team4EventPayload {
    UUID eventId;
    String type;
    Instant occurredAt;
    String userId;
    Long courseOfferingId;
    UUID materialId;
    Integer version;
}
