package bg.tu.unicloud.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * UC-106: verifies the real Spring-managed Tracer/Propagator (brought in by
 * micrometer-tracing-bridge-otel) actually produce a usable W3C {@code traceparent} header -
 * the whole point of this class existing instead of calling Tracer/Propagator inline at every
 * outbound call site.
 */
@SpringBootTest
class TraceHeaderPropagatorTest {

    private static final String TRACEPARENT_PATTERN = "00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}";

    @Autowired
    private TraceHeaderPropagator traceHeaderPropagator;

    @Autowired
    private Tracer tracer;

    @Test
    void returnsNoHeadersWhenThereIsNoActiveSpan() {
        Map<String, String> headers = traceHeaderPropagator.currentTraceHeaders();

        assertThat(headers).doesNotContainKey("traceparent");
    }

    @Test
    void returnsTraceparentForTheCurrentlyActiveSpan() {
        Span span = tracer.nextSpan().name("test-span").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            Map<String, String> headers = traceHeaderPropagator.currentTraceHeaders();

            assertThat(headers).containsKey("traceparent");
            assertThat(headers.get("traceparent")).matches(TRACEPARENT_PATTERN);
        } finally {
            span.end();
        }
    }

    @Test
    void inNewSpanMakesASpanActiveForTheDurationOfTheWork() {
        Map<String, String> headers = traceHeaderPropagator.inNewSpan(
                "team-dispatch", traceHeaderPropagator::currentTraceHeaders);

        assertThat(headers).containsKey("traceparent");
        assertThat(headers.get("traceparent")).matches(TRACEPARENT_PATTERN);
        // The span started by inNewSpan must not leak past its own call.
        assertThat(traceHeaderPropagator.currentTraceHeaders()).doesNotContainKey("traceparent");
    }
}
