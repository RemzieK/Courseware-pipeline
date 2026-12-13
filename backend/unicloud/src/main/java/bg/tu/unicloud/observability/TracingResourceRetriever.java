package bg.tu.unicloud.observability;

import com.nimbusds.jose.util.Resource;
import com.nimbusds.jose.util.ResourceRetriever;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * UC-106: fetches Team 1's JWKS with the current request's {@code traceparent} header attached,
 * so the call shows up as a child span of the request that triggered it. Nimbus's own {@code
 * DefaultResourceRetriever} only supports a static header map set once at construction, which
 * can't carry a different trace context on every call - this reimplements the same GET-with-
 * timeouts contract so the header can be computed fresh per request.
 */
public class TracingResourceRetriever implements ResourceRetriever {

    private final TraceHeaderPropagator traceHeaderPropagator;
    private final HttpClient httpClient;
    private final Duration readTimeout;

    public TracingResourceRetriever(TraceHeaderPropagator traceHeaderPropagator, int connectTimeoutMs, int readTimeoutMs) {
        this.traceHeaderPropagator = traceHeaderPropagator;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        this.readTimeout = Duration.ofMillis(readTimeoutMs);
    }

    @Override
    public Resource retrieveResource(URL url) throws IOException {
        try {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(toUri(url))
                    .timeout(readTimeout)
                    .header("Accept", "application/json")
                    .GET();
            traceHeaderPropagator.currentTraceHeaders().forEach(requestBuilder::header);

            HttpResponse<String> response = httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("Неуспешен HTTP статус от Екип 1 JWKS endpoint: " + response.statusCode());
            }
            String contentType = response.headers().firstValue("Content-Type").orElse(null);
            return new Resource(response.body(), contentType);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Прекъснато изтегляне на JWKS от Екип 1.", e);
        }
    }

    private static URI toUri(URL url) throws IOException {
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            throw new IOException("Невалиден URI за JWKS endpoint на Екип 1.", e);
        }
    }
}
