package bg.tu.unicloud.integration;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Slf4j
@Service
public class Team1ResilienceService {

    public static final String CIRCUIT_BREAKER_NAME = "team1";
    public static final String BULKHEAD_NAME = "team1";

    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;
    private final TimeLimiter timeLimiter;
    private final ExecutorService executor;

    public Team1ResilienceService(
            MeterRegistry meterRegistry,
            @Value("${unicloud.resilience.team1.timeout:1s}") Duration timeout,
            @Value("${unicloud.resilience.team1.sliding-window-size:20}") int slidingWindowSize,
            @Value("${unicloud.resilience.team1.failure-rate-threshold:50}") float failureRateThreshold,
            @Value("${unicloud.resilience.team1.slow-call-rate-threshold:50}") float slowCallRateThreshold,
            @Value("${unicloud.resilience.team1.slow-call-duration:1s}") Duration slowCallDuration,
            @Value("${unicloud.resilience.team1.wait-duration-in-open-state:30s}") Duration waitDurationInOpenState,
            @Value("${unicloud.resilience.team1.permitted-calls-in-half-open-state:3}") int permittedCallsInHalfOpenState,
            @Value("${unicloud.resilience.team1.bulkhead-max-concurrent-calls:4}") int bulkheadMaxConcurrentCalls) {
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(slidingWindowSize)
                .failureRateThreshold(failureRateThreshold)
                .slowCallRateThreshold(slowCallRateThreshold)
                .slowCallDurationThreshold(slowCallDuration)
                .waitDurationInOpenState(waitDurationInOpenState)
                .permittedNumberOfCallsInHalfOpenState(permittedCallsInHalfOpenState)
                .build();
        CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(circuitBreakerConfig);
        circuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER_NAME);

        BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(bulkheadMaxConcurrentCalls)
                .maxWaitDuration(Duration.ZERO)
                .build();
        BulkheadRegistry bulkheadRegistry = BulkheadRegistry.of(bulkheadConfig);
        bulkhead = bulkheadRegistry.bulkhead(BULKHEAD_NAME);

        timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
                .timeoutDuration(timeout)
                .cancelRunningFuture(true)
                .build());

        executor = Executors.newFixedThreadPool(bulkheadMaxConcurrentCalls);
        bindCircuitBreakerMetrics(meterRegistry, circuitBreaker);
        bindBulkheadMetrics(meterRegistry, bulkhead);
    }

    public <T> T execute(Supplier<T> call) throws Exception {
        Supplier<T> decorated = Bulkhead.decorateSupplier(
                bulkhead,
                CircuitBreaker.decorateSupplier(circuitBreaker, call));

        try {
            return timeLimiter.executeFutureSupplier(() ->
                    CompletableFuture.supplyAsync(decorated, executor));
        } catch (Exception e) {
            if (e.getCause() instanceof TimeoutException) {
                log.warn("Team 1 call timed out after configured resilience timeout");
            }
            throw e;
        }
    }

    public CircuitBreaker getCircuitBreaker() {
        return circuitBreaker;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private void bindCircuitBreakerMetrics(MeterRegistry meterRegistry, CircuitBreaker breaker) {
        meterRegistry.gauge("resilience4j.circuitbreaker.state",
                Tags.of("name", breaker.getName()),
                breaker,
                value -> switch (value.getState()) {
                    case CLOSED -> 0.0;
                    case OPEN -> 1.0;
                    case HALF_OPEN -> 0.5;
                    default -> 2.0;
                });
    }

    private void bindBulkheadMetrics(MeterRegistry meterRegistry, Bulkhead configuredBulkhead) {
        meterRegistry.gauge("resilience4j.bulkhead.available.concurrent.calls",
                Tags.of("name", configuredBulkhead.getName()),
                configuredBulkhead,
                value -> value.getMetrics().getAvailableConcurrentCalls());
    }
}
