package bg.tu.unicloud.integration;

import bg.tu.unicloud.observability.TraceHeaderPropagator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically triggers {@link Team4WebhookDispatcher}. Kept separate from the dispatcher
 * itself so tests can disable the timer (no background dispatch racing assertions) while
 * still autowiring the dispatcher bean and calling it manually at a deterministic point.
 * <p>
 * UC-106: each cycle gets its own root span - there's no live request to inherit a trace from
 * in a background job - so the delivery step itself is still traced and carries a real
 * {@code traceparent} to Team 4, instead of sending none at all.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "integrations.team4.dispatcher.enabled", matchIfMissing = true)
public class Team4DispatchScheduler {

    private final Team4WebhookDispatcher dispatcher;
    private final TraceHeaderPropagator traceHeaderPropagator;

    @Scheduled(fixedDelayString = "${integrations.team4.dispatcher.fixed-delay-ms:15000}")
    public void dispatch() {
        int delivered = traceHeaderPropagator.inNewSpan("team4.dispatch", dispatcher::dispatchPendingEvents);
        if (delivered > 0) {
            log.info("Team4 dispatch cycle delivered {} event(s)", delivered);
        }
    }
}
