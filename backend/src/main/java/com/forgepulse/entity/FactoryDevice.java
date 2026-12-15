package com.forgepulse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("factory_device")
public class FactoryDevice {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String deviceId;
    private String deviceName;
    private String lineCode;
    private String deviceType;
    private BigDecimal idealCycleTimeSec;
    private String desiredState;
    private String reportedState;
    private Long desiredVersion;
    private Long reportedVersion;
    private LocalDateTime lastSeenAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public void setDeviceName(String deviceName) {
        this.deviceName = deviceName;
    }

    public String getLineCode() {
        return lineCode;
    }

    public void setLineCode(String lineCode) {
        this.lineCode = lineCode;
    }

    public String getDeviceType() {
        return deviceType;
    }

    public void setDeviceType(String deviceType) {
        this.deviceType = deviceType;
    }

    public BigDecimal getIdealCycleTimeSec() {
        return idealCycleTimeSec;
    }

    public void setIdealCycleTimeSec(BigDecimal idealCycleTimeSec) {
        this.idealCycleTimeSec = idealCycleTimeSec;
    }

    public String getDesiredState() {
        return desiredState;
    }

    public void setDesiredState(String desiredState) {
        this.desiredState = desiredState;
    }

    public String getReportedState() {
        return reportedState;
    }

    public void setReportedState(String reportedState) {
        this.reportedState = reportedState;
    }

    public Long getDesiredVersion() {
        return desiredVersion;
    }

    public void setDesiredVersion(Long desiredVersion) {
        this.desiredVersion = desiredVersion;
    }

    public Long getReportedVersion() {
        return reportedVersion;
    }

    public void setReportedVersion(Long reportedVersion) {
        this.reportedVersion = reportedVersion;
    }

    public LocalDateTime getLastSeenAt() {
        return lastSeenAt;
    }

    public void setLastSeenAt(LocalDateTime lastSeenAt) {
        this.lastSeenAt = lastSeenAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
