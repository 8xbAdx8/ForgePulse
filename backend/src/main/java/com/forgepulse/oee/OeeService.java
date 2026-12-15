package com.forgepulse.oee;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.FactoryDevice;
import com.forgepulse.mapper.FactoryDeviceMapper;
import com.forgepulse.oee.OeeCalculator.DeviceOeeDetail;
import com.forgepulse.oee.OeeCalculator.OeeResult;
import com.forgepulse.storage.TdengineTelemetryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * 基于 TDengine 3 原生时间窗口聚合（INTERVAL）与 MySQL 设备理论节拍的实时 OEE 计算引擎。
 */
@Service
public class OeeService {

    private static final Logger log = LoggerFactory.getLogger(OeeService.class);

    private final JdbcTemplate tdengineJdbcTemplate;
    private final TdengineTelemetryRepository telemetryRepository;
    private final FactoryDeviceMapper deviceMapper;

    public OeeService(@Qualifier("tdengineJdbcTemplate") JdbcTemplate tdengineJdbcTemplate,
                      TdengineTelemetryRepository telemetryRepository,
                      FactoryDeviceMapper deviceMapper) {
        this.tdengineJdbcTemplate = tdengineJdbcTemplate;
        this.telemetryRepository = telemetryRepository;
        this.deviceMapper = deviceMapper;
    }

    /**
     * 计算全厂或指定产线在过去 N 小时内的实时 OEE 汇总及各设备明细。
     * <p>
     * 通过 TDengine 按 (device_id, INTERVAL(1m)) 双维度时间窗口聚合，避免设备多次启停之间的空窗扭曲时长估算。
     */
    public OeeSummaryResponse getSummary(String lineCode, int hours) {
        int safeHours = Math.max(1, Math.min(hours, 168));
        LambdaQueryWrapper<FactoryDevice> devQuery = new LambdaQueryWrapper<FactoryDevice>()
                .orderByAsc(FactoryDevice::getDeviceId);
        if (StringUtils.hasText(lineCode)) {
            devQuery.eq(FactoryDevice::getLineCode, lineCode.trim());
        }
        List<FactoryDevice> devices = deviceMapper.selectList(devQuery);

        String db = telemetryRepository.getDatabase();
        String whereLine = StringUtils.hasText(lineCode)
                ? " AND line_code = '" + TdengineTelemetryRepository.escapeSql(lineCode.trim()) + "'"
                : "";

        // 按设备 + 1 分钟对齐时间窗聚合，过滤掉设备停机空洞
        String sql = String.format(Locale.ROOT,
                "SELECT device_id, COUNT(*) AS total_cnt, " +
                        "SUM(CASE WHEN status = 'RUNNING' THEN 1 ELSE 0 END) AS run_cnt, " +
                        "SUM(good_count) AS good_sum, SUM(bad_count) AS bad_sum, " +
                        "FIRST(ts) AS first_ts, LAST(ts) AS last_ts " +
                        "FROM %s.st_device_telemetry " +
                        "WHERE ts >= NOW - %dh%s " +
                        "PARTITION BY device_id INTERVAL(1m)",
                db, safeHours, whereLine);

        Map<String, DeviceWindowAccumulator> accMap = new HashMap<>();
        try {
            tdengineJdbcTemplate.query(sql, rs -> {
                String devId = rs.getString("device_id");
                long totalCnt = rs.getLong("total_cnt");
                long runCnt = rs.getLong("run_cnt");
                long goodSum = rs.getLong("good_sum");
                long badSum = rs.getLong("bad_sum");
                Timestamp firstTs = rs.getTimestamp("first_ts");
                Timestamp lastTs = rs.getTimestamp("last_ts");

                double stepSec = OeeCalculator.estimateStepSeconds(
                        totalCnt,
                        firstTs != null ? firstTs.getTime() : 0L,
                        lastTs != null ? lastTs.getTime() : 0L);

                DeviceWindowAccumulator acc = accMap.computeIfAbsent(devId, k -> new DeviceWindowAccumulator());
                acc.plannedTimeSec += totalCnt * stepSec;
                acc.runTimeSec += runCnt * stepSec;
                acc.goodCount += goodSum;
                acc.badCount += badSum;
                acc.sampleCount += totalCnt;
            });
        } catch (Exception ex) {
            log.warn("TDengine OEE 产线聚合查询异常 (lineCode={}, hours={}): {}", lineCode, safeHours, ex.getMessage());
        }

        List<DeviceOeeDetail> details = new ArrayList<>(devices.size());
        int activeDevices = 0;
        int noDataDevices = 0;

        for (FactoryDevice dev : devices) {
            double idealCycle = dev.getIdealCycleTimeSec() == null ? 0.0 : dev.getIdealCycleTimeSec().doubleValue();
            DeviceWindowAccumulator acc = accMap.get(dev.getDeviceId());
            if (acc == null || acc.sampleCount == 0) {
                noDataDevices++;
                details.add(new DeviceOeeDetail(
                        dev.getDeviceId(),
                        dev.getDeviceName(),
                        dev.getLineCode(),
                        idealCycle,
                        false,
                        0.0, 0.0, 0.0, 0.0,
                        0.0, 0.0, 0.0,
                        0L, 0L
                ));
            } else {
                activeDevices++;
                OeeResult r = OeeCalculator.calculate(
                        acc.plannedTimeSec,
                        acc.runTimeSec,
                        acc.goodCount,
                        acc.badCount,
                        idealCycle);
                details.add(new DeviceOeeDetail(
                        dev.getDeviceId(),
                        dev.getDeviceName(),
                        dev.getLineCode(),
                        idealCycle,
                        true,
                        r.availability(),
                        r.performance(),
                        r.quality(),
                        r.oee(),
                        r.plannedTimeSec(),
                        r.runTimeSec(),
                        r.idealOutputTimeSec(),
                        r.goodCount(),
                        r.badCount()
                ));
            }
        }

        OeeResult summary = OeeCalculator.aggregateWeighted(details);
        return new OeeSummaryResponse(
                StringUtils.hasText(lineCode) ? lineCode.trim() : "ALL",
                safeHours,
                Instant.now().toEpochMilli(),
                devices.size(),
                activeDevices,
                noDataDevices,
                summary.availability(),
                summary.performance(),
                summary.quality(),
                summary.oee(),
                summary.plannedTimeSec(),
                summary.runTimeSec(),
                summary.goodCount(),
                summary.badCount(),
                details
        );
    }

    /**
     * 查询单台设备在指定时间窗内按对齐桶（INTERVAL）聚合的 OEE 趋势序列。
     */
    public OeeTrendResponse getDeviceTrend(String deviceId, int hours, Integer bucketMinutes) {
        if (!StringUtils.hasText(deviceId)) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        FactoryDevice device = deviceMapper.selectOne(
                new LambdaQueryWrapper<FactoryDevice>().eq(FactoryDevice::getDeviceId, deviceId.trim()));
        if (device == null) {
            throw new NoSuchElementException("设备不存在: deviceId=" + deviceId);
        }

        int safeHours = Math.max(1, Math.min(hours, 168));
        int safeBucketMin = bucketMinutes != null
                ? Math.max(1, Math.min(bucketMinutes, 60))
                : (safeHours <= 2 ? 1 : (safeHours <= 12 ? 5 : 15));

        double idealCycle = device.getIdealCycleTimeSec() == null ? 0.0 : device.getIdealCycleTimeSec().doubleValue();
        String db = telemetryRepository.getDatabase();
        String subTable = TdengineTelemetryRepository.toSubTableName(device.getDeviceId());

        String sql = String.format(Locale.ROOT,
                "SELECT _WSTART AS w_start, _WEND AS w_end, COUNT(*) AS total_cnt, " +
                        "SUM(CASE WHEN status = 'RUNNING' THEN 1 ELSE 0 END) AS run_cnt, " +
                        "SUM(good_count) AS good_sum, SUM(bad_count) AS bad_sum, " +
                        "FIRST(ts) AS first_ts, LAST(ts) AS last_ts " +
                        "FROM %s.%s WHERE ts >= NOW - %dh INTERVAL(%dm) ORDER BY _WSTART ASC",
                db, subTable, safeHours, safeBucketMin);

        List<OeeTrendPoint> points = new ArrayList<>();
        try {
            tdengineJdbcTemplate.query(sql, rs -> {
                Timestamp wStart = rs.getTimestamp("w_start");
                Timestamp wEnd = rs.getTimestamp("w_end");
                long totalCnt = rs.getLong("total_cnt");
                long runCnt = rs.getLong("run_cnt");
                long goodSum = rs.getLong("good_sum");
                long badSum = rs.getLong("bad_sum");
                Timestamp firstTs = rs.getTimestamp("first_ts");
                Timestamp lastTs = rs.getTimestamp("last_ts");

                double stepSec = OeeCalculator.estimateStepSeconds(
                        totalCnt,
                        firstTs != null ? firstTs.getTime() : 0L,
                        lastTs != null ? lastTs.getTime() : 0L);

                OeeResult r = OeeCalculator.calculate(
                        totalCnt * stepSec,
                        runCnt * stepSec,
                        goodSum,
                        badSum,
                        idealCycle);

                points.add(new OeeTrendPoint(
                        wStart != null ? wStart.getTime() : 0L,
                        wEnd != null ? wEnd.getTime() : 0L,
                        r.availability(),
                        r.performance(),
                        r.quality(),
                        r.oee(),
                        r.goodCount(),
                        r.badCount()
                ));
            });
        } catch (Exception ex) {
            // 子表尚未生成数据时优雅返回空趋势
            log.debug("设备 {} 尚无趋势数据: {}", device.getDeviceId(), ex.getMessage());
        }

        return new OeeTrendResponse(
                device.getDeviceId(),
                device.getDeviceName(),
                device.getLineCode(),
                idealCycle,
                safeHours,
                safeBucketMin,
                points
        );
    }

    private static final class DeviceWindowAccumulator {
        double plannedTimeSec = 0.0;
        double runTimeSec = 0.0;
        long goodCount = 0L;
        long badCount = 0L;
        long sampleCount = 0L;
    }

    public record OeeSummaryResponse(
            String lineCode,
            int hours,
            long computedAt,
            int totalDeviceCount,
            int activeDeviceCount,
            int noDataDeviceCount,
            double availability,
            double performance,
            double quality,
            double oee,
            double plannedTimeSec,
            double runTimeSec,
            long goodCount,
            long badCount,
            List<DeviceOeeDetail> devices
    ) {
    }

    public record OeeTrendPoint(
            long windowStart,
            long windowEnd,
            double availability,
            double performance,
            double quality,
            double oee,
            long goodCount,
            long badCount
    ) {
    }

    public record OeeTrendResponse(
            String deviceId,
            String deviceName,
            String lineCode,
            double idealCycleTimeSec,
            int hours,
            int bucketMinutes,
            List<OeeTrendPoint> points
    ) {
    }
}
