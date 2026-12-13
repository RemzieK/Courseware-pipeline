package bg.tu.unicloud.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.Callable;

/**
 * UC-106: "заявки към партньорите (време, грешки)" - one {@code partner.requests} timer,
 * tagged by {@code partner} (team1/team3/team4) and {@code outcome} (success/error), so every
 * outbound call's latency and failure rate is visible per partner in Grafana (UC-89).
 */
@Component
public class PartnerMetrics {

    private final MeterRegistry meterRegistry;

    public PartnerMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public <T> T timed(String partner, Callable<T> call) throws Exception {
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            return call.call();
        } catch (Exception e) {
            outcome = "error";
            throw e;
        } finally {
            sample.stop(Timer.builder("partner.requests")
                    .description("Duration of outbound calls to a partner (Team 1, 3 or 4)")
                    .tag("partner", partner)
                    .tag("outcome", outcome)
                    .publishPercentileHistogram()
                    .register(meterRegistry));
        }
    }
}
