package com.forgepulse.storage;

import com.forgepulse.config.ForgePulseProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 启动时自动初始化 TDengine 3 时序数据库与超级表 st_device_telemetry。
 */
@Component
public class TdengineSchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(TdengineSchemaInitializer.class);
    private static final Pattern SAFE_IDENT = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");

    private final JdbcTemplate tdengineJdbcTemplate;
    private final ForgePulseProperties properties;

    public TdengineSchemaInitializer(@Qualifier("tdengineJdbcTemplate") JdbcTemplate tdengineJdbcTemplate,
                                     ForgePulseProperties properties) {
        this.tdengineJdbcTemplate = tdengineJdbcTemplate;
        this.properties = properties;
    }

    @PostConstruct
    public void initSchema() {
        String db = properties.getTdengine().getDatabase();
        if (!SAFE_IDENT.matcher(db).matches()) {
            throw new IllegalArgumentException("非法的 TDengine 数据库名: " + db);
        }
        int keepDays = Math.max(1, properties.getTdengine().getKeepDays());

        String createDbSql = String.format(
                "CREATE DATABASE IF NOT EXISTS %s KEEP %d DURATION 10 BUFFER 16 WAL_LEVEL 1",
                db, keepDays);

        String createStableSql = String.format("""
                CREATE STABLE IF NOT EXISTS %s.st_device_telemetry (
                    ts TIMESTAMP,
                    temperature DOUBLE,
                    vibration DOUBLE,
                    rpm DOUBLE,
                    status VARCHAR(32),
                    good_count INT,
                    bad_count INT
                ) TAGS (
                    device_id VARCHAR(64),
                    line_code VARCHAR(32)
                )
                """, db);

        int maxAttempts = 5;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                tdengineJdbcTemplate.execute(createDbSql);
                tdengineJdbcTemplate.execute(createStableSql);
                String version = tdengineJdbcTemplate.queryForObject("SELECT SERVER_VERSION()", String.class);
                log.info("TDengine {} 初始化完成：数据库={}，超级表=st_device_telemetry", version, db);
                return;
            } catch (Exception ex) {
                log.warn("TDengine Schema 初始化第 {}/{} 次尝试失败: {}", attempt, maxAttempts, ex.getMessage());
                if (attempt == maxAttempts) {
                    throw new IllegalStateException("TDengine 数据库与超级表初始化失败", ex);
                }
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("TDengine 初始化等待被中断", ie);
                }
            }
        }
    }
}
