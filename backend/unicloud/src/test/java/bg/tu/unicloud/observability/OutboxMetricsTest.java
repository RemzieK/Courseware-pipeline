package bg.tu.unicloud.observability;

import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.Team3NotificationStatus;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * UC-106: "outbox (чакащи, неуспели)" - gauges reflect the live repository counts, so a stuck
 * partner is visible on the dashboard as a growing queue before anyone notices it from reports.
 */
@ExtendWith(MockitoExtension.class)
class OutboxMetricsTest {

    @Mock
    private IntegrationEventRepository integrationEventRepository;

    @Mock
    private Team3NotificationEventRepository team3NotificationEventRepository;

    @Test
    void gaugesReflectLiveRepositoryCounts() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        when(integrationEventRepository.countByStatus(IntegrationEventStatus.PENDING)).thenReturn(5L);
        when(integrationEventRepository.countByStatus(IntegrationEventStatus.FAILED)).thenReturn(2L);
        when(team3NotificationEventRepository.countByStatus(Team3NotificationStatus.PENDING)).thenReturn(3L);

        OutboxMetrics outboxMetrics = new OutboxMetrics(
                meterRegistry, integrationEventRepository, team3NotificationEventRepository);
        outboxMetrics.registerGauges();

        assertThat(meterRegistry.get("outbox.events.pending").tag("partner", "team4").gauge().value())
                .isEqualTo(5.0);
        assertThat(meterRegistry.get("outbox.events.failed").tag("partner", "team4").gauge().value())
                .isEqualTo(2.0);
        assertThat(meterRegistry.get("outbox.events.pending").tag("partner", "team3").gauge().value())
                .isEqualTo(3.0);

        // Gauges read through to the repository live, not a one-time snapshot at registration.
        when(integrationEventRepository.countByStatus(IntegrationEventStatus.PENDING)).thenReturn(9L);
        assertThat(meterRegistry.get("outbox.events.pending").tag("partner", "team4").gauge().value())
                .isEqualTo(9.0);
    }
}
