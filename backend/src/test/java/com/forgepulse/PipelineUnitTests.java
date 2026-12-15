package com.forgepulse;

import com.forgepulse.ingest.IngestPipelineMetrics;
import com.forgepulse.storage.TdengineTelemetryRepository;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PipelineUnitTests {

    @Test
    void shouldNormalizeSubTableNameSafely() {
        assertThat(TdengineTelemetryRepository.toSubTableName("DEV-001")).isEqualTo("t_dev_001");
        assertThat(TdengineTelemetryRepository.toSubTableName("DEV-L1/A#09")).isEqualTo("t_dev_l1_a_09");
    }

    @Test
    void shouldTrackIngestMetricsAccurately() {
        IngestPipelineMetrics metrics = new IngestPipelineMetrics();
        metrics.recordReceived();
        metrics.recordEnqueued();
        metrics.recordDropped();
        metrics.recordFlushSuccess(200, 12);
        metrics.recordFlushSuccess(100, 8);

        assertThat(metrics.getReceivedTotal()).isEqualTo(1);
        assertThat(metrics.getEnqueuedTotal()).isEqualTo(1);
        assertThat(metrics.getDroppedTotal()).isEqualTo(1);
        assertThat(metrics.getFlushBatchTotal()).isEqualTo(2);
        assertThat(metrics.getPersistedRowsTotal()).isEqualTo(300);
        assertThat(metrics.getAvgFlushDurationMs()).isEqualTo(10.0);
        assertThat(metrics.getMaxFlushDurationMs()).isEqualTo(12);
    }
}
