package com.forgepulse;

import com.forgepulse.oee.OeeCalculator;
import com.forgepulse.oee.OeeCalculator.DeviceOeeDetail;
import com.forgepulse.oee.OeeCalculator.OeeResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class OeeCalculatorUnitTests {

    @Test
    void shouldCalculateStandardOeeAccurately() {
        // 计划 100s，运行 80s (A=0.80)；理想节拍 0.5s，产 140 件(良品 126 + 不良品 14)
        // P = (140 * 0.5) / 80 = 70 / 80 = 0.875
        // Q = 126 / 140 = 0.90
        // OEE = 0.80 * 0.875 * 0.90 = 0.63
        OeeResult res = OeeCalculator.calculate(100.0, 80.0, 126, 14, 0.5);

        assertThat(res.availability()).isCloseTo(0.8, within(1e-4));
        assertThat(res.performance()).isCloseTo(0.875, within(1e-4));
        assertThat(res.quality()).isCloseTo(0.9, within(1e-4));
        assertThat(res.oee()).isCloseTo(0.63, within(1e-4));
        assertThat(res.totalCount()).isEqualTo(140);
    }

    @Test
    void shouldHandleDivideByZeroAndEmptyDataSafely() {
        OeeResult zeroAll = OeeCalculator.calculate(0.0, 0.0, 0, 0, 0.5);
        assertThat(zeroAll.availability()).isZero();
        assertThat(zeroAll.performance()).isZero();
        assertThat(zeroAll.quality()).isZero();
        assertThat(zeroAll.oee()).isZero();

        // 有计划时间但 100% 停机（runTime=0）
        OeeResult allStopped = OeeCalculator.calculate(60.0, 0.0, 0, 0, 0.5);
        assertThat(allStopped.availability()).isZero();
        assertThat(allStopped.performance()).isZero();
        assertThat(allStopped.quality()).isZero();
        assertThat(allStopped.oee()).isZero();

        // 运行中但无产出（totalCount=0）
        OeeResult noOutput = OeeCalculator.calculate(60.0, 60.0, 0, 0, 0.5);
        assertThat(noOutput.availability()).isEqualTo(1.0);
        assertThat(noOutput.performance()).isZero();
        assertThat(noOutput.quality()).isZero();
        assertThat(noOutput.oee()).isZero();

        // 理论节拍非法（<= 0）
        OeeResult invalidCycle = OeeCalculator.calculate(60.0, 60.0, 50, 0, 0.0);
        assertThat(invalidCycle.performance()).isZero();
        assertThat(invalidCycle.oee()).isZero();
    }

    @Test
    void shouldCapPerformanceAtOneWhenOverSpeed() {
        // 理论节拍 1.0s，运行 50s 产 80 件，原始 P=1.6 应封顶为 1.0
        OeeResult res = OeeCalculator.calculate(50.0, 50.0, 80, 0, 1.0);
        assertThat(res.availability()).isEqualTo(1.0);
        assertThat(res.performance()).isEqualTo(1.0);
        assertThat(res.quality()).isEqualTo(1.0);
        assertThat(res.oee()).isEqualTo(1.0);
    }

    @Test
    void shouldIgnoreNoDataDevicesInWeightedLineSummary() {
        DeviceOeeDetail active = new DeviceOeeDetail(
                "DEV-001", "CNC-1", "LINE-A", 0.5, true,
                0.8, 0.875, 0.9, 0.63, 100.0, 80.0, 70.0, 126, 14);
        DeviceOeeDetail noData = new DeviceOeeDetail(
                "DEV-002", "CNC-2", "LINE-A", 0.5, false,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0);

        OeeResult lineSummary = OeeCalculator.aggregateWeighted(List.of(active, noData));
        assertThat(lineSummary.oee()).isCloseTo(0.63, within(1e-4));
        assertThat(lineSummary.totalCount()).isEqualTo(140);
    }

    @Test
    void shouldClampEstimatedStepSecondsAgainstOutageGaps() {
        // 10 个点分布在 1000 秒跨度（中间存在长断流空洞），应被夹逼至上限 10.0s
        assertThat(OeeCalculator.estimateStepSeconds(10, 0L, 1_000_000L)).isEqualTo(10.0);
        // 正常 0.5s 间隔（21 个点跨度 10s）
        assertThat(OeeCalculator.estimateStepSeconds(21, 0L, 10_000L)).isCloseTo(0.5, within(1e-6));
        // 单点默认 1.0s
        assertThat(OeeCalculator.estimateStepSeconds(1, 1000L, 1000L)).isEqualTo(1.0);
    }
}
