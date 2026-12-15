package com.forgepulse.oee;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 工业 OEE（设备综合效率）核心公式计算器（纯函数、无外部依赖，便于严格边界单元测试）。
 * <p>
 * 定义：
 * - 时间开动率 A (Availability) = runTimeSec / plannedTimeSec
 * - 性能开动率 P (Performance)  = (totalProduced * idealCycleTimeSec) / runTimeSec
 * - 良品率 Q (Quality)          = goodCount / totalProduced
 * - 综合 OEE                    = A * P * Q
 * <p>
 * 边界处理规则：
 * 1. 分母为 0 或负数时对应比率安全归 0，绝不返回 NaN / Infinity；
 * 2. 所有比率严格夹逼在 [0.0, 1.0]（超节拍场景 P 封顶 1.0，防止掩盖 A/Q 损失）；
 * 3. 多设备产线汇总采用时间与产量加权聚合，无数据设备单独计数不拉偏均值。
 */
public final class OeeCalculator {

    private static final double MIN_STEP_SEC = 0.05;
    private static final double MAX_STEP_SEC = 10.0;
    private static final double DEFAULT_SINGLE_SAMPLE_STEP_SEC = 1.0;

    private OeeCalculator() {
    }

    /**
     * 结合单时间桶的起止时间戳与样本数，估算单条采样代表的有效时长（秒）。
     * 限制在 [MIN_STEP_SEC, MAX_STEP_SEC] 防止单点或长断流空洞导致时长失真。
     */
    public static double estimateStepSeconds(long totalSamples, long firstTsMs, long lastTsMs) {
        if (totalSamples <= 0) {
            return 0.0;
        }
        if (totalSamples == 1 || lastTsMs <= firstTsMs) {
            return DEFAULT_SINGLE_SAMPLE_STEP_SEC;
        }
        double rawStep = (lastTsMs - firstTsMs) / 1000.0 / (totalSamples - 1);
        return Math.max(MIN_STEP_SEC, Math.min(rawStep, MAX_STEP_SEC));
    }

    public static OeeResult calculate(double plannedTimeSec,
                                      double runTimeSec,
                                      long goodCount,
                                      long badCount,
                                      double idealCycleTimeSec) {
        long safeGood = Math.max(0L, goodCount);
        long safeBad = Math.max(0L, badCount);
        long totalProduced = safeGood + safeBad;
        double safePlanned = Math.max(0.0, plannedTimeSec);
        double safeRun = Math.max(0.0, Math.min(runTimeSec, safePlanned > 0 ? safePlanned : runTimeSec));

        double availability = safePlanned > 0.0 ? clamp01(safeRun / safePlanned) : 0.0;
        double idealOutputTimeSec = (idealCycleTimeSec > 0.0 && totalProduced > 0)
                ? totalProduced * idealCycleTimeSec
                : 0.0;
        double performance = (safeRun > 0.0 && idealCycleTimeSec > 0.0)
                ? clamp01(idealOutputTimeSec / safeRun)
                : 0.0;
        double quality = totalProduced > 0 ? clamp01((double) safeGood / totalProduced) : 0.0;
        double oee = clamp01(availability * performance * quality);

        return new OeeResult(
                round4(availability),
                round4(performance),
                round4(quality),
                round4(oee),
                round2(safePlanned),
                round2(safeRun),
                round2(idealOutputTimeSec),
                safeGood,
                safeBad,
                totalProduced
        );
    }

    /**
     * 产线级加权聚合计算：仅统计 hasData=true 的活跃设备，避免未开机/无数据设备拉偏分母。
     */
    public static OeeResult aggregateWeighted(List<DeviceOeeDetail> devices) {
        double sumPlanned = 0.0;
        double sumRun = 0.0;
        double sumIdealOutputTime = 0.0;
        long sumGood = 0L;
        long sumBad = 0L;

        for (DeviceOeeDetail d : devices) {
            if (!d.hasData()) {
                continue;
            }
            sumPlanned += Math.max(0.0, d.plannedTimeSec());
            sumRun += Math.max(0.0, d.runTimeSec());
            sumIdealOutputTime += Math.max(0.0, d.idealOutputTimeSec());
            sumGood += Math.max(0L, d.goodCount());
            sumBad += Math.max(0L, d.badCount());
        }

        long totalProduced = sumGood + sumBad;
        double availability = sumPlanned > 0.0 ? clamp01(sumRun / sumPlanned) : 0.0;
        double performance = sumRun > 0.0 ? clamp01(sumIdealOutputTime / sumRun) : 0.0;
        double quality = totalProduced > 0 ? clamp01((double) sumGood / totalProduced) : 0.0;
        double oee = clamp01(availability * performance * quality);

        return new OeeResult(
                round4(availability),
                round4(performance),
                round4(quality),
                round4(oee),
                round2(sumPlanned),
                round2(sumRun),
                round2(sumIdealOutputTime),
                sumGood,
                sumBad,
                totalProduced
        );
    }

    private static double clamp01(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0) {
            return 0.0;
        }
        return Math.min(1.0, value);
    }

    private static double round4(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public record OeeResult(
            double availability,
            double performance,
            double quality,
            double oee,
            double plannedTimeSec,
            double runTimeSec,
            double idealOutputTimeSec,
            long goodCount,
            long badCount,
            long totalCount
    ) {
    }

    public record DeviceOeeDetail(
            String deviceId,
            String deviceName,
            String lineCode,
            double idealCycleTimeSec,
            boolean hasData,
            double availability,
            double performance,
            double quality,
            double oee,
            double plannedTimeSec,
            double runTimeSec,
            double idealOutputTimeSec,
            long goodCount,
            long badCount
    ) {
    }
}
