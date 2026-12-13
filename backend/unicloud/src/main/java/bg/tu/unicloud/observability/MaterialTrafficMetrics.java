package bg.tu.unicloud.observability;

import bg.tu.unicloud.model.MaterialType;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * UC-108 (docs/FINOPS.md section 4, "метрика за дял на попаденията"): records every material
 * file download the backend actually serves, so the dashboard (UC-89) can show both "трафик на
 * материал" (bytes served, by material type - the same grain FINOPS.md's own cost model already
 * uses for PDF/PPTX/video) and the origin side of "дял от кеша".
 * <p>
 * The backend only ever sees requests that reach it - a real CDN cache HIT never touches
 * origin at all, so these counters can't report the true edge-level hit ratio by themselves
 * (that needs Cloudflare's own analytics, combined in Grafana). What they DO show honestly:
 * how much of our material traffic is for content that's eligible to be cached at all versus
 * content that correctly never is (hidden/draft/exam materials, docs/POSTMORTEM-week3.md
 * incident 3) - a flat 100% "not cacheable" share is itself the signal that nothing is
 * offloadable to the CDN right now (see the {@code cacheable} tag's javadoc at the call site in
 * {@link bg.tu.unicloud.service.MaterialService}).
 */
@Component
public class MaterialTrafficMetrics {

    private final MeterRegistry meterRegistry;

    public MaterialTrafficMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordDownload(MaterialType materialType, boolean cacheable, long fileSizeBytes) {
        meterRegistry.counter("origin.requests", "cacheable", String.valueOf(cacheable)).increment();
        meterRegistry.counter("material.traffic.bytes", "material_type", materialType.name())
                .increment(fileSizeBytes);
    }
}
