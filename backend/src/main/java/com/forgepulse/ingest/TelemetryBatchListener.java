package com.forgepulse.ingest;

import com.forgepulse.model.TelemetryMessage;

import java.util.List;

@FunctionalInterface
public interface TelemetryBatchListener {
    void onBatchProcessed(List<TelemetryMessage> batch);
}
