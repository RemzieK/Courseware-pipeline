package bg.tu.unicloud.integration;

import bg.tu.unicloud.observability.TraceHeaderPropagator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically triggers {@link Team3NotificationDispatcher}. Kept separate from the dispatcher
 * itself so tests can disable the timer and call the dispatcher manually at a deterministic
 * point, same convention as {@link Team4DispatchScheduler}.
 * <p>
 * UC-106: each cycle gets its own root span, same reasoning as {@link Team4DispatchScheduler}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "integrations.team3.dispatcher.enabled", matchIfMissing = true)
public class Team3DispatchScheduler {

    private final Team3NotificationDispatcher dispatcher;
    private final TraceHeaderPropagator traceHeaderPropagator;

    @Scheduled(fixedDelayString = "${integrations.team3.dispatcher.fixed-delay-ms:15000}")
    public void dispatch() {
        int delivered = traceHeaderPropagator.inNewSpan("team3.dispatch", dispatcher::dispatchPendingEvents);
        if (delivered > 0) {
            log.info("Team3 dispatch cycle delivered {} notification(s)", delivered);
        }
    }
}
