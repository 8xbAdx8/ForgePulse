export interface PipelineMetrics {
  mqttConnected: boolean
  queueSize: number
  queueCapacity: number
  batchSizeThreshold: number
  flushIntervalMs: number
  receivedTotal: number
  enqueuedTotal: number
  droppedTotal: number
  parseErrorTotal: number
  flushBatchTotal: number
  flushFailedBatchTotal: number
  persistedRowsTotal: number
  lastFlushDurationMs: number
  avgFlushDurationMs: number
  p95FlushDurationMs: number
  p99FlushDurationMs: number
  maxFlushDurationMs: number
  lastBatchSize: number
  heartbeatUpdatesTotal: number
  onlineDeviceCount: number
  tdengineTotalRows: number
  activeRuleCount: number
  alertsTriggeredTotal: number
  alertsSuppressedTotal: number
  pendingShadowSyncCount: number
}

export interface DeviceSummary {
  deviceId: string
  deviceName: string
  lineCode: string
  deviceType: string
  idealCycleTimeSec: number
  online: boolean
  desiredState: string | null
  reportedState: string | null
  desiredVersion: number
  reportedVersion: number
  shadowSynced: boolean
  lastSeenAt: string | null
}

export interface TelemetryPoint {
  ts: number
  temperature: number
  vibration: number
  rpm: number
  status: string
  goodCount: number
  badCount: number
}

export interface DeviceCommandRequest {
  action: 'STOP' | 'START' | 'SET_RPM'
  targetRpm?: number
}

export interface CommandResult {
  commandId: string
  deviceId: string
  action: string
  desiredVersion: number
  reportedVersion: number
  published: boolean
  desiredState: string
  reportedState: string
}

export interface AlertRule {
  id: number
  ruleName: string
  scopeType: 'LINE' | 'DEVICE'
  lineCode: string | null
  deviceId: string | null
  metricName: 'temperature' | 'vibration' | 'rpm'
  operator: '>' | '>=' | '<' | '<='
  threshold: number
  consecutiveCount: number
  cooldownSeconds: number
  severity: 'INFO' | 'WARNING' | 'CRITICAL'
  enabled: boolean
  createdAt?: string
  updatedAt?: string
}

export type AlertRulePayload = Omit<AlertRule, 'id' | 'createdAt' | 'updatedAt'>

export interface AlertEvent {
  id: number
  ruleId: number
  ruleName: string
  deviceId: string
  lineCode: string
  metricName: string
  metricValue: number
  threshold: number
  severity: 'INFO' | 'WARNING' | 'CRITICAL'
  status: 'OPEN' | 'ACKED'
  message: string
  triggeredAt: string
  ackedAt: string | null
  ackedBy: string | null
  ackNote: string | null
}

export interface DeviceOeeDetail {
  deviceId: string
  deviceName: string
  lineCode: string
  idealCycleTimeSec: number
  hasData: boolean
  availability: number
  performance: number
  quality: number
  oee: number
  plannedTimeSec: number
  runTimeSec: number
  idealOutputTimeSec: number
  goodCount: number
  badCount: number
}

export interface OeeSummaryResponse {
  lineCode: string
  hours: number
  computedAt: number
  totalDeviceCount: number
  activeDeviceCount: number
  noDataDeviceCount: number
  availability: number
  performance: number
  quality: number
  oee: number
  plannedTimeSec: number
  runTimeSec: number
  goodCount: number
  badCount: number
  devices: DeviceOeeDetail[]
}

export interface OeeTrendPoint {
  windowStart: number
  windowEnd: number
  availability: number
  performance: number
  quality: number
  oee: number
  goodCount: number
  badCount: number
}

export interface OeeTrendResponse {
  deviceId: string
  deviceName: string
  lineCode: string
  idealCycleTimeSec: number
  hours: number
  bucketMinutes: number
  points: OeeTrendPoint[]
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const resp = await fetch(url, {
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers || {})
    },
    ...init
  })
  if (!resp.ok) {
    let errMsg = `HTTP ${resp.status}`
    try {
      const body = await resp.json()
      if (body?.message) errMsg = body.message
    } catch {
      // ignore json parse error
    }
    throw new Error(errMsg)
  }
  if (resp.status === 204) {
    return undefined as T
  }
  return resp.json() as Promise<T>
}

export const api = {
  getPipelineMetrics(): Promise<PipelineMetrics> {
    return request('/api/monitor/pipeline')
  },

  listDevices(lineCode?: string): Promise<DeviceSummary[]> {
    const qs = lineCode ? `?lineCode=${encodeURIComponent(lineCode)}` : ''
    return request(`/api/devices${qs}`)
  },

  getDevice(deviceId: string): Promise<DeviceSummary> {
    return request(`/api/devices/${encodeURIComponent(deviceId)}`)
  },

  getDeviceTelemetry(deviceId: string, minutes = 30, limit = 120): Promise<TelemetryPoint[]> {
    return request(`/api/devices/${encodeURIComponent(deviceId)}/telemetry?minutes=${minutes}&limit=${limit}`)
  },

  sendDeviceCommand(deviceId: string, payload: DeviceCommandRequest): Promise<CommandResult> {
    return request(`/api/devices/${encodeURIComponent(deviceId)}/command`, {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  getOeeSummary(lineCode?: string, hours = 8): Promise<OeeSummaryResponse> {
    const params = new URLSearchParams({ hours: String(hours) })
    if (lineCode && lineCode !== 'ALL') params.set('lineCode', lineCode)
    return request(`/api/oee/summary?${params.toString()}`)
  },

  getOeeTrend(deviceId: string, hours = 2, bucketMinutes = 1): Promise<OeeTrendResponse> {
    const params = new URLSearchParams({
      deviceId,
      hours: String(hours),
      bucketMinutes: String(bucketMinutes)
    })
    return request(`/api/oee/trend?${params.toString()}`)
  },

  listRules(): Promise<AlertRule[]> {
    return request('/api/rules')
  },

  createRule(payload: AlertRulePayload): Promise<AlertRule> {
    return request('/api/rules', { method: 'POST', body: JSON.stringify(payload) })
  },

  updateRule(id: number, payload: AlertRulePayload): Promise<AlertRule> {
    return request(`/api/rules/${id}`, { method: 'PUT', body: JSON.stringify(payload) })
  },

  toggleRule(id: number, enabled: boolean): Promise<AlertRule> {
    return request(`/api/rules/${id}/enabled`, { method: 'PATCH', body: JSON.stringify({ enabled }) })
  },

  deleteRule(id: number): Promise<void> {
    return request(`/api/rules/${id}`, { method: 'DELETE' })
  },

  listAlerts(params?: { status?: string; deviceId?: string; lineCode?: string; limit?: number }): Promise<AlertEvent[]> {
    const qs = new URLSearchParams()
    if (params?.status) qs.set('status', params.status)
    if (params?.deviceId) qs.set('deviceId', params.deviceId)
    if (params?.lineCode) qs.set('lineCode', params.lineCode)
    qs.set('limit', String(params?.limit ?? 100))
    return request(`/api/alerts?${qs.toString()}`)
  },

  ackAlert(id: number, ackedBy = 'operator', ackNote = '大屏人工确认'): Promise<AlertEvent> {
    return request(`/api/alerts/${id}/ack`, {
      method: 'POST',
      body: JSON.stringify({ ackedBy, ackNote })
    })
  }
}
