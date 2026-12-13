package bg.tu.unicloud.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * UC-106: "заявки към партньорите (време, грешки)" - one {@code partner.requests} timer per
 * partner, tagged by outcome, so Grafana can graph latency and failure rate separately per team.
 */
class PartnerMetricsTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final PartnerMetrics partnerMetrics = new PartnerMetrics(meterRegistry);

    @Test
    void recordsSuccessfulCallUnderSuccessOutcome() throws Exception {
        String result = partnerMetrics.timed("team1", () -> "ok");

        assertThat(result).isEqualTo("ok");
        assertThat(meterRegistry.get("partner.requests")
                .tag("partner", "team1")
                .tag("outcome", "success")
                .timer()
                .count()).isEqualTo(1);
    }

    @Test
    void recordsFailedCallUnderErrorOutcomeAndRethrows() {
        assertThatThrownBy(() -> partnerMetrics.timed("team4", () -> {
            throw new IllegalStateException("Team 4 unavailable");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(meterRegistry.get("partner.requests")
                .tag("partner", "team4")
                .tag("outcome", "error")
                .timer()
                .count()).isEqualTo(1);
    }

    @Test
    void tracksEachPartnerUnderItsOwnTag() throws Exception {
        partnerMetrics.timed("team3", () -> "ok");
        partnerMetrics.timed("team4", () -> "ok");

        assertThat(meterRegistry.get("partner.requests").tag("partner", "team3").timer().count()).isEqualTo(1);
        assertThat(meterRegistry.get("partner.requests").tag("partner", "team4").timer().count()).isEqualTo(1);
    }
}
