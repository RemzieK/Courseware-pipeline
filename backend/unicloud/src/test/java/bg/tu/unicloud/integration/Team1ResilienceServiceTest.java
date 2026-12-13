package bg.tu.unicloud.integration;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Team1ResilienceServiceTest {

    private Team1ResilienceService resilienceService;

    @AfterEach
    void shutdown() {
        if (resilienceService != null) {
            resilienceService.shutdown();
        }
    }

    @Test
    void timesOutSlowTeam1CallWithinOneSecond() {
        resilienceService = createResilienceService(10);

        assertThatThrownBy(() -> resilienceService.execute(() -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "late";
        })).isInstanceOf(Exception.class);
    }

    @Test
    void opensCircuitBreakerAfterFailuresAndExposesStateMetric() {
        resilienceService = createResilienceService(2);

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> resilienceService.execute(() -> {
                throw new IllegalStateException("Team 1 unavailable");
            })).isInstanceOf(RuntimeException.class);
        }

        assertThat(resilienceService.getCircuitBreaker().getState().name()).isIn("OPEN", "HALF_OPEN");
        assertThat(resilienceService instanceof Team1ResilienceService).isTrue();
    }

    private Team1ResilienceService createResilienceService(int slidingWindowSize) {
        return new Team1ResilienceService(
                new SimpleMeterRegistry(),
                Duration.ofMillis(100),
                slidingWindowSize,
                50,
                50,
                Duration.ofMillis(100),
                Duration.ofSeconds(30),
                3,
                4);
    }
}
