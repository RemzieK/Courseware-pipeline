package bg.tu.unicloud.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * UC-106: propagates the current trace context to partners (Teams 1, 3, 4) that aren't called
 * through an auto-instrumented Spring HTTP client, by producing the {@code traceparent} (and
 * {@code tracestate}, if present) header(s) for whatever span is currently active.
 * <p>
 * Team 1's JWKS fetch runs inside the request's own span, so {@link #currentTraceHeaders()}
 * there carries that request's trace forward automatically. The Team 3/4 dispatchers run on a
 * background {@code @Scheduled} thread with no request to inherit - {@link #inNewSpan(String,
 * Supplier)} gives each dispatch cycle its own root span so the delivery step itself is still
 * traced and carries a real {@code traceparent}, instead of sending none at all.
 */
@Component
public class TraceHeaderPropagator {

    private final Tracer tracer;
    private final Propagator propagator;

    public TraceHeaderPropagator(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public Map<String, String> currentTraceHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        TraceContext context = tracer.currentTraceContext().context();
        if (context == null) {
            return headers;
        }
        propagator.inject(context, headers, Map::put);
        return headers;
    }

    public <T> T inNewSpan(String name, Supplier<T> work) {
        Span span = tracer.nextSpan().name(name).start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return work.get();
        } finally {
            span.end();
        }
    }
}
