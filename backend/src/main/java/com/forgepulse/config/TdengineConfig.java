package com.forgepulse.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * TDengine 3 独立连接池配置（基于 WebSocket JDBC）。
 * <p>
 * 刻意不将 TDengine 的 HikariDataSource 暴露为 Spring DataSource Bean，
 * 以确保 Spring Boot 自动配置的 MySQL 主数据源、Flyway 与 MyBatis-Plus 互不干扰。
 */
@Configuration
public class TdengineConfig implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(TdengineConfig.class);

    private HikariDataSource tdengineDataSource;

    @Bean(name = "tdengineJdbcTemplate")
    public JdbcTemplate tdengineJdbcTemplate(ForgePulseProperties properties) {
        ForgePulseProperties.Tdengine cfg = properties.getTdengine();
        String jdbcUrl = String.format("jdbc:TAOS-WS://%s:%d/?charset=UTF-8&timezone=Asia/Shanghai",
                cfg.getHost(), cfg.getPort());

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("forgepulse-tdengine-pool");
        hikari.setDriverClassName("com.taosdata.jdbc.ws.WebSocketDriver");
        hikari.setJdbcUrl(jdbcUrl);
        hikari.setUsername(cfg.getUsername());
        hikari.setPassword(cfg.getPassword());
        hikari.setMaximumPoolSize(cfg.getPoolMaxSize());
        hikari.setMinimumIdle(cfg.getPoolMinIdle());
        hikari.setConnectionTimeout(10_000L);
        hikari.setIdleTimeout(300_000L);
        hikari.setMaxLifetime(1_800_000L);
        hikari.setConnectionTestQuery("SELECT SERVER_VERSION()");

        this.tdengineDataSource = new HikariDataSource(hikari);
        log.info("TDengine WebSocket 连接池已初始化: {}:{} (target db={})",
                cfg.getHost(), cfg.getPort(), cfg.getDatabase());
        return new JdbcTemplate(this.tdengineDataSource);
    }

    @Override
    public void destroy() {
        if (this.tdengineDataSource != null && !this.tdengineDataSource.isClosed()) {
            log.info("正在关闭 TDengine 连接池...");
            this.tdengineDataSource.close();
        }
    }
}
