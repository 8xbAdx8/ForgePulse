package com.forgepulse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "forgepulse")
public class ForgePulseProperties {

    private Mqtt mqtt = new Mqtt();
    private Tdengine tdengine = new Tdengine();
    private Ingest ingest = new Ingest();

    public Mqtt getMqtt() {
        return mqtt;
    }

    public void setMqtt(Mqtt mqtt) {
        this.mqtt = mqtt;
    }

    public Tdengine getTdengine() {
        return tdengine;
    }

    public void setTdengine(Tdengine tdengine) {
        this.tdengine = tdengine;
    }

    public Ingest getIngest() {
        return ingest;
    }

    public void setIngest(Ingest ingest) {
        this.ingest = ingest;
    }

    public static class Mqtt {
        private boolean enabled = true;
        private String brokerUrl = "tcp://127.0.0.1:1883";
        private String clientId = "forgepulse-backend-ingest";
        private String username = "";
        private String password = "";
        private String telemetryTopic = "factory/+/telemetry";
        private int qos = 1;
        private int connectionTimeoutSec = 10;
        private int keepAliveIntervalSec = 30;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBrokerUrl() {
            return brokerUrl;
        }

        public void setBrokerUrl(String brokerUrl) {
            this.brokerUrl = brokerUrl;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getTelemetryTopic() {
            return telemetryTopic;
        }

        public void setTelemetryTopic(String telemetryTopic) {
            this.telemetryTopic = telemetryTopic;
        }

        public int getQos() {
            return qos;
        }

        public void setQos(int qos) {
            this.qos = qos;
        }

        public int getConnectionTimeoutSec() {
            return connectionTimeoutSec;
        }

        public void setConnectionTimeoutSec(int connectionTimeoutSec) {
            this.connectionTimeoutSec = connectionTimeoutSec;
        }

        public int getKeepAliveIntervalSec() {
            return keepAliveIntervalSec;
        }

        public void setKeepAliveIntervalSec(int keepAliveIntervalSec) {
            this.keepAliveIntervalSec = keepAliveIntervalSec;
        }
    }

    public static class Tdengine {
        private String host = "127.0.0.1";
        private int port = 6041;
        private String database = "forgepulse_ts";
        private String username = "root";
        private String password;
        private int keepDays = 365;
        private int poolMaxSize = 16;
        private int poolMinIdle = 4;

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public String getDatabase() {
            return database;
        }

        public void setDatabase(String database) {
            this.database = database;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public int getKeepDays() {
            return keepDays;
        }

        public void setKeepDays(int keepDays) {
            this.keepDays = keepDays;
        }

        public int getPoolMaxSize() {
            return poolMaxSize;
        }

        public void setPoolMaxSize(int poolMaxSize) {
            this.poolMaxSize = poolMaxSize;
        }

        public int getPoolMinIdle() {
            return poolMinIdle;
        }

        public void setPoolMinIdle(int poolMinIdle) {
            this.poolMinIdle = poolMinIdle;
        }
    }

    public static class Ingest {
        private int queueCapacity = 20000;
        private int batchSize = 200;
        private long flushIntervalMs = 500;
        private long heartbeatTtlSeconds = 15;
        private String heartbeatKeyPrefix = "forgepulse:device:heartbeat:";

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public long getFlushIntervalMs() {
            return flushIntervalMs;
        }

        public void setFlushIntervalMs(long flushIntervalMs) {
            this.flushIntervalMs = flushIntervalMs;
        }

        public long getHeartbeatTtlSeconds() {
            return heartbeatTtlSeconds;
        }

        public void setHeartbeatTtlSeconds(long heartbeatTtlSeconds) {
            this.heartbeatTtlSeconds = heartbeatTtlSeconds;
        }

        public String getHeartbeatKeyPrefix() {
            return heartbeatKeyPrefix;
        }

        public void setHeartbeatKeyPrefix(String heartbeatKeyPrefix) {
            this.heartbeatKeyPrefix = heartbeatKeyPrefix;
        }
    }
}
