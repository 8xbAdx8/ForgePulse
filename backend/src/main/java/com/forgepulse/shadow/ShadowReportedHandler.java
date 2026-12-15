package com.forgepulse.shadow;

@FunctionalInterface
public interface ShadowReportedHandler {
    void onShadowReported(String deviceId, String payload);
}
