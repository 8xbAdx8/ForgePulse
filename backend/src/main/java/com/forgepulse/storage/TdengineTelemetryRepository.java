package com.forgepulse.storage;

import com.forgepulse.config.ForgePulseProperties;
import com.forgepulse.model.TelemetryMessage;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TDengine 3 遥测批量写入与时序查询仓储。
 */
@Repository
public class TdengineTelemetryRepository {

    private final JdbcTemplate tdengineJdbcTemplate;
    private final String database;

    public TdengineTelemetryRepository(@Qualifier("tdengineJdbcTemplate") JdbcTemplate tdengineJdbcTemplate,
                                       ForgePulseProperties properties,
                                       TdengineSchemaInitializer ignoredInitializer) {
        this.tdengineJdbcTemplate = tdengineJdbcTemplate;
        this.database = properties.getTdengine().getDatabase();
    }

    public int batchInsert(List<TelemetryMessage> batch) {
        if (batch == null || batch.isEmpty()) {
            return 0;
        }

        Map<String, List<TelemetryMessage>> grouped = new LinkedHashMap<>();
        for (TelemetryMessage msg : batch) {
            grouped.computeIfAbsent(msg.getDeviceId(), k -> new ArrayList<>()).add(msg);
        }

        StringBuilder sql = new StringBuilder(batch.size() * 96);
        sql.append("INSERT INTO");

        for (Map.Entry<String, List<TelemetryMessage>> entry : grouped.entrySet()) {
            String deviceId = entry.getKey();
            List<TelemetryMessage> rows = entry.getValue();
            String lineCode = rows.get(0).getLineCode();
            String subTable = toSubTableName(deviceId);

            sql.append(' ')
                    .append(database).append('.').append(subTable)
                    .append(" USING ").append(database).append(".st_device_telemetry")
                    .append(" TAGS ('").append(escapeSql(deviceId)).append("', '")
                    .append(escapeSql(lineCode)).append("') VALUES");

            for (TelemetryMessage row : rows) {
                sql.append(String.format(Locale.ROOT,
                        " (%d, %.4f, %.4f, %.2f, '%s', %d, %d)",
                        row.getTs(),
                        row.getTemperature(),
                        row.getVibration(),
                        row.getRpm(),
                        escapeSql(row.getStatus()),
                        row.getGoodCount(),
                        row.getBadCount()));
            }
        }

        tdengineJdbcTemplate.execute(sql.toString());
        return batch.size();
    }

    public long countTotalRows() {
        Long count = tdengineJdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + database + ".st_device_telemetry",
                Long.class);
        return count == null ? 0L : count;
    }

    public List<TelemetryPoint> queryRecentTelemetry(String deviceId, int minutes, int limit) {
        int safeMinutes = Math.max(1, Math.min(minutes, 1440));
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String subTable = toSubTableName(deviceId);

        String sql = String.format(Locale.ROOT,
                "SELECT ts, temperature, vibration, rpm, status, good_count, bad_count " +
                        "FROM %s.%s WHERE ts >= NOW - %dm ORDER BY ts DESC LIMIT %d",
                database, subTable, safeMinutes, safeLimit);

        try {
            List<TelemetryPoint> descList = tdengineJdbcTemplate.query(sql, (rs, rowNum) -> {
                Timestamp ts = rs.getTimestamp("ts");
                return new TelemetryPoint(
                        ts != null ? ts.getTime() : 0L,
                        rs.getDouble("temperature"),
                        rs.getDouble("vibration"),
                        rs.getDouble("rpm"),
                        rs.getString("status"),
                        rs.getInt("good_count"),
                        rs.getInt("bad_count")
                );
            });
            List<TelemetryPoint> ascList = new ArrayList<>(descList);
            Collections.reverse(ascList);
            return ascList;
        } catch (Exception ex) {
            // 子表尚未产生数据时（新设备尚未上报）返回空列表
            return List.of();
        }
    }

    public String getDatabase() {
        return database;
    }

    public static String toSubTableName(String deviceId) {
        String normalized = deviceId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (normalized.isEmpty()) {
            normalized = "unknown";
        }
        return "t_" + normalized;
    }

    public static String escapeSql(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\\", "\\\\").replace("'", "\\'");
    }

    public record TelemetryPoint(
            long ts,
            double temperature,
            double vibration,
            double rpm,
            String status,
            int goodCount,
            int badCount
    ) {
    }
}
