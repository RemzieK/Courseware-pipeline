package bg.tu.unicloud.observability;

import bg.tu.unicloud.model.MaterialType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * UC-108 (docs/FINOPS.md §4): "дял от кеша и трафик на материал" - one counter per download
 * for the origin-side cache-eligibility split, one for bytes served by material type.
 */
class MaterialTrafficMetricsTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final MaterialTrafficMetrics metrics = new MaterialTrafficMetrics(meterRegistry);

    @Test
    void recordsCacheableAndNonCacheableOriginRequestsSeparately() {
        metrics.recordDownload(MaterialType.NOTES, true, 10_000_000L);
        metrics.recordDownload(MaterialType.ASSIGNMENT_TESTS, false, 500_000L);
        metrics.recordDownload(MaterialType.NOTES, true, 10_000_000L);

        assertThat(meterRegistry.get("origin.requests").tag("cacheable", "true").counter().count())
                .isEqualTo(2);
        assertThat(meterRegistry.get("origin.requests").tag("cacheable", "false").counter().count())
                .isEqualTo(1);
    }

    @Test
    void accumulatesBytesServedPerMaterialType() {
        metrics.recordDownload(MaterialType.PRESENTATION, true, 15_000_000L);
        metrics.recordDownload(MaterialType.PRESENTATION, true, 15_000_000L);
        metrics.recordDownload(MaterialType.VIDEO_LINK, false, 300_000_000L);

        assertThat(meterRegistry.get("material.traffic.bytes")
                .tag("material_type", "PRESENTATION").counter().count())
                .isEqualTo(30_000_000.0);
        assertThat(meterRegistry.get("material.traffic.bytes")
                .tag("material_type", "VIDEO_LINK").counter().count())
                .isEqualTo(300_000_000.0);
    }
}
