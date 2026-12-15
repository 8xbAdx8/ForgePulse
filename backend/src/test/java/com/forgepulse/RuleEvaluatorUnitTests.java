package com.forgepulse;

import com.forgepulse.model.TelemetryMessage;
import com.forgepulse.rule.RuleEvaluatorService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RuleEvaluatorUnitTests {

    @Test
    void shouldCompareOperatorsCorrectly() {
        assertThat(RuleEvaluatorService.compare(90.5, ">", 90.0)).isTrue();
        assertThat(RuleEvaluatorService.compare(90.0, ">", 90.0)).isFalse();
        assertThat(RuleEvaluatorService.compare(90.0, ">=", 90.0)).isTrue();
        assertThat(RuleEvaluatorService.compare(10.0, "<", 20.0)).isTrue();
        assertThat(RuleEvaluatorService.compare(20.0, "<=", 20.0)).isTrue();
    }

    @Test
    void shouldExtractTelemetryMetrics() {
        TelemetryMessage msg = new TelemetryMessage();
        msg.setTemperature(88.5);
        msg.setVibration(3.2);
        msg.setRpm(1650.0);

        assertThat(RuleEvaluatorService.extractMetric(msg, "temperature")).isEqualTo(88.5);
        assertThat(RuleEvaluatorService.extractMetric(msg, "vibration")).isEqualTo(3.2);
        assertThat(RuleEvaluatorService.extractMetric(msg, "rpm")).isEqualTo(1650.0);
        assertThat(RuleEvaluatorService.extractMetric(msg, "unknown")).isNull();
    }
}
