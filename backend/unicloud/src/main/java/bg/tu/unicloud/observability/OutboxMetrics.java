package bg.tu.unicloud.observability;

import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.Team3NotificationStatus;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * UC-106: "outbox (чакащи, неуспели)" - gauges backed directly by a row count, so a stuck
 * partner shows up as a growing queue on the dashboard (UC-89) well before anyone notices it
 * from user reports.
 */
@Component
public class OutboxMetrics {

    private final MeterRegistry meterRegistry;
    private final IntegrationEventRepository integrationEventRepository;
    private final Team3NotificationEventRepository team3NotificationEventRepository;

    public OutboxMetrics(
            MeterRegistry meterRegistry,
            IntegrationEventRepository integrationEventRepository,
            Team3NotificationEventRepository team3NotificationEventRepository) {
        this.meterRegistry = meterRegistry;
        this.integrationEventRepository = integrationEventRepository;
        this.team3NotificationEventRepository = team3NotificationEventRepository;
    }

    @PostConstruct
    void registerGauges() {
        Gauge.builder("outbox.events.pending", integrationEventRepository,
                        repo -> repo.countByStatus(IntegrationEventStatus.PENDING))
                .description("Pending outbox events, by partner")
                .tag("partner", "team4")
                .register(meterRegistry);
        Gauge.builder("outbox.events.failed", integrationEventRepository,
                        repo -> repo.countByStatus(IntegrationEventStatus.FAILED))
                .description("Dead-lettered outbox events, by partner")
                .tag("partner", "team4")
                .register(meterRegistry);
        Gauge.builder("outbox.events.pending", team3NotificationEventRepository,
                        repo -> repo.countByStatus(Team3NotificationStatus.PENDING))
                .description("Pending outbox events, by partner")
                .tag("partner", "team3")
                .register(meterRegistry);
    }
}
