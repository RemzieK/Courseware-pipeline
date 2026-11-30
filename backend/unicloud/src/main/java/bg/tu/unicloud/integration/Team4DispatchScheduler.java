package bg.tu.unicloud.integration;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically triggers {@link Team4WebhookDispatcher}. Kept separate from the dispatcher
 * itself so tests can disable the timer (no background dispatch racing assertions) while
 * still autowiring the dispatcher bean and calling it manually at a deterministic point.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "integrations.team4.dispatcher.enabled", matchIfMissing = true)
public class Team4DispatchScheduler {

    private final Team4WebhookDispatcher dispatcher;

    @Scheduled(fixedDelayString = "${integrations.team4.dispatcher.fixed-delay-ms:15000}")
    public void dispatch() {
        int delivered = dispatcher.dispatchPendingEvents();
        if (delivered > 0) {
            log.info("Team4 dispatch cycle delivered {} event(s)", delivered);
        }
    }
}
