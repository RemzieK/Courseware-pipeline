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

/**
 * Timeout + circuit breaker + bulkhead for calls to Team 3 (AutoJudge), per
 * docs/ADR-002-resilience.md section 3 (UC-105): 3s timeout, opens at >=50% failures over the
 * last 10 calls, stays open 60s. Unlike {@link Team1ResilienceService}, every call here is made
 * from the background {@link Team3NotificationDispatcher}, never from a request thread - a
 * rejected or failed call just leaves its outbox row PENDING for the next dispatch cycle.
 */
@Slf4j
@Service
public class Team3ResilienceService {

    public static final String CIRCUIT_BREAKER_NAME = "team3";
    public static final String BULKHEAD_NAME = "team3";

    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;
    private final TimeLimiter timeLimiter;
    private final ExecutorService executor;

    public Team3ResilienceService(
            MeterRegistry meterRegistry,
            @Value("${unicloud.resilience.team3.timeout:3s}") Duration timeout,
            @Value("${unicloud.resilience.team3.sliding-window-size:10}") int slidingWindowSize,
            @Value("${unicloud.resilience.team3.failure-rate-threshold:50}") float failureRateThreshold,
            @Value("${unicloud.resilience.team3.wait-duration-in-open-state:60s}") Duration waitDurationInOpenState,
            @Value("${unicloud.resilience.team3.permitted-calls-in-half-open-state:3}") int permittedCallsInHalfOpenState,
            @Value("${unicloud.resilience.team3.bulkhead-max-concurrent-calls:4}") int bulkheadMaxConcurrentCalls) {
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(slidingWindowSize)
                .failureRateThreshold(failureRateThreshold)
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
                log.warn("Team 3 call timed out after configured resilience timeout");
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
