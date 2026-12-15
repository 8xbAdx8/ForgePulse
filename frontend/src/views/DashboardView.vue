<template>
  <div class="dashboard-page">
    <!-- 顶部控制栏 -->
    <div class="toolbar">
      <div class="toolbar-left">
        <el-radio-group v-model="selectedLine" @change="refreshOeeAndTrend">
          <el-radio-button value="ALL">全厂总览</el-radio-button>
          <el-radio-button value="LINE-A">LINE-A</el-radio-button>
          <el-radio-button value="LINE-B">LINE-B</el-radio-button>
          <el-radio-button value="LINE-C">LINE-C</el-radio-button>
        </el-radio-group>

        <el-select v-model="selectedHours" style="width: 120px" @change="refreshOeeAndTrend">
          <el-option :value="1" label="近 1 小时" />
          <el-option :value="4" label="近 4 小时" />
          <el-option :value="8" label="近 8 小时" />
          <el-option :value="24" label="近 24 小时" />
        </el-select>
      </div>

      <div class="toolbar-right">
        <el-tag :type="sseConnected ? 'success' : 'danger'" effect="dark" round>
          <span class="fp-pulse-dot" :class="sseConnected ? 'online' : 'offline'" />
          SSE 实时流：{{ sseConnected ? '已连接' : '重连中...' }}
        </el-tag>
        <el-button type="primary" plain size="small" :loading="loading" @click="refreshAll">刷新数据</el-button>
      </div>
    </div>

    <!-- KPI 卡片区 -->
    <section class="fp-kpi-grid">
      <div class="fp-card">
        <div class="fp-kpi-label">设备实时在线率（Redis 15s TTL）</div>
        <div class="fp-kpi-value" style="color: #38bdf8">{{ onlineRateText }}</div>
        <div class="fp-kpi-sub">在线 {{ onlineDeviceCount }} / 总计 {{ totalDeviceCount }} 台设备</div>
      </div>

      <div class="fp-card">
        <div class="fp-kpi-label">未确认异常告警（OPEN）</div>
        <div class="fp-kpi-value" :style="{ color: openAlertCount > 0 ? '#ef4444' : '#22c55e' }">
          {{ openAlertCount }}
        </div>
        <div class="fp-kpi-sub">
          已触发 {{ pipeline?.alertsTriggeredTotal ?? 0 }} · 防抖收敛 {{ pipeline?.alertsSuppressedTotal ?? 0 }} 次
        </div>
      </div>

      <div class="fp-card">
        <div class="fp-kpi-label">综合 OEE（{{ selectedLine === 'ALL' ? '全厂' : selectedLine }} · 近 {{ selectedHours }}h）</div>
        <div class="fp-kpi-value" style="color: #22c55e">{{ pct(oeeSummary?.oee) }}</div>
        <div class="fp-kpi-sub">
          A {{ pct(oeeSummary?.availability) }} · P {{ pct(oeeSummary?.performance) }} · Q {{ pct(oeeSummary?.quality) }}
        </div>
      </div>

      <div class="fp-card">
        <div class="fp-kpi-label">TDengine 批量落盘性能</div>
        <div class="fp-kpi-value" style="color: #f59e0b">
          {{ pipeline ? `${pipeline.avgFlushDurationMs.toFixed(1)} ms` : '--' }}
        </div>
        <div class="fp-kpi-sub">
          总行数 {{ pipeline?.tdengineTotalRows ?? 0 }} · P99 {{ pipeline?.p99FlushDurationMs ?? 0 }}ms · 丢弃 {{ pipeline?.droppedTotal ?? 0 }}
        </div>
      </div>
    </section>

    <!-- 中部：OEE 仪表盘 + OEE 趋势折线图 -->
    <section class="charts-grid">
      <div class="fp-card">
        <div class="fp-section-title">
          <span>实时 OEE 仪表盘与三要素分解</span>
          <span class="muted-meta">
            活跃设备 {{ oeeSummary?.activeDeviceCount ?? 0 }} / {{ oeeSummary?.totalDeviceCount ?? 0 }}
            （无数据 {{ oeeSummary?.noDataDeviceCount ?? 0 }}）
          </span>
        </div>
        <div ref="gaugeChartEl" class="chart-box" style="height: 250px" />
        <div class="apq-bars">
          <div class="apq-row">
            <span>时间开动率 (A)</span>
            <el-progress :percentage="toPercentNum(oeeSummary?.availability)" color="#38bdf8" :stroke-width="10" />
          </div>
          <div class="apq-row">
            <span>性能开动率 (P)</span>
            <el-progress :percentage="toPercentNum(oeeSummary?.performance)" color="#a855f7" :stroke-width="10" />
          </div>
          <div class="apq-row">
            <span>良品率 (Q)</span>
            <el-progress :percentage="toPercentNum(oeeSummary?.quality)" color="#22c55e" :stroke-width="10" />
          </div>
          <div class="output-summary">
            <span>良品：<b>{{ oeeSummary?.goodCount ?? 0 }}</b> 件</span>
            <span>不良品：<b style="color: #f59e0b">{{ oeeSummary?.badCount ?? 0 }}</b> 件</span>
            <span>运行时长：<b>{{ oeeSummary?.runTimeSec ?? 0 }}s</b> / {{ oeeSummary?.plannedTimeSec ?? 0 }}s</span>
          </div>
        </div>
      </div>

      <div class="fp-card">
        <div class="fp-section-title">
          <span>设备 OEE 实时趋势（TDengine 对齐窗口聚合）</span>
          <el-select
            v-model="trendDeviceId"
            filterable
            size="small"
            style="width: 190px"
            placeholder="选择设备"
            @change="loadTrend"
          >
            <el-option
              v-for="dev in oeeSummary?.devices ?? []"
              :key="dev.deviceId"
              :value="dev.deviceId"
              :label="`${dev.deviceId} (${dev.lineCode})`"
            />
          </el-select>
        </div>
        <div ref="trendChartEl" class="chart-box" style="height: 365px" />
      </div>
    </section>

    <!-- 下部：SSE 实时告警滚动列表 + 实时遥测流 -->
    <section class="bottom-grid">
      <div class="fp-card">
        <div class="fp-section-title">
          <span>SSE 实时告警事件流</span>
          <router-link to="/alerts" class="link-more">前往告警中心 →</router-link>
        </div>
        <div class="alert-stream-list" v-if="liveAlerts.length > 0">
          <div
            v-for="item in liveAlerts"
            :key="item.id"
            class="alert-row"
            :class="[item.severity.toLowerCase(), { acked: item.status === 'ACKED' }]"
          >
            <div class="alert-row-head">
              <div class="alert-row-tags">
                <el-tag :type="severityTagType(item.severity)" size="small" effect="dark">{{ item.severity }}</el-tag>
                <span class="fp-mono device-tag">{{ item.deviceId }}</span>
                <span class="rule-title">{{ item.ruleName }}</span>
              </div>
              <div class="alert-row-actions">
                <span class="time-text">{{ formatDateTime(item.triggeredAt) }}</span>
                <el-button
                  v-if="item.status === 'OPEN'"
                  size="small"
                  type="warning"
                  plain
                  @click="quickAck(item)"
                >
                  一键 ACK
                </el-button>
                <el-tag v-else size="small" type="success" effect="plain">已确认</el-tag>
              </div>
            </div>
            <div class="alert-row-msg">{{ item.message }}</div>
          </div>
        </div>
        <el-empty v-else description="暂无告警事件，系统运行平稳" :image-size="64" />
      </div>

      <div class="fp-card">
        <div class="fp-section-title">
          <span>实时遥测变化抽样（SSE 推送）</span>
          <span class="muted-meta">队列深度 {{ pipeline?.queueSize ?? 0 }} / {{ pipeline?.queueCapacity ?? 20000 }}</span>
        </div>
        <el-table :data="telemetryHighlights" size="small" max-height="320" empty-text="等待设备遥测上报...">
          <el-table-column prop="deviceId" label="设备" width="95">
            <template #default="{ row }">
              <span class="fp-mono">{{ row.deviceId }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="lineCode" label="产线" width="80" />
          <el-table-column label="温度 (°C)" width="95">
            <template #default="{ row }">
              <span :style="{ color: row.temperature > 85 ? '#ef4444' : '#e2e8f0', fontWeight: row.temperature > 85 ? 700 : 400 }">
                {{ row.temperature.toFixed(1) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="振动" width="80">
            <template #default="{ row }">{{ row.vibration.toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="转速" width="85">
            <template #default="{ row }">{{ row.rpm.toFixed(0) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag :type="statusTagType(row.status)" size="small">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import {
  api,
  type AlertEvent,
  type OeeSummaryResponse,
  type OeeTrendResponse,
  type PipelineMetrics
} from '@/api/client'

interface LiveTelemetry {
  deviceId: string
  lineCode: string
  ts: number
  temperature: number
  vibration: number
  rpm: number
  status: string
}

const selectedLine = ref('ALL')
const selectedHours = ref(8)
const trendDeviceId = ref('DEV-001')
const loading = ref(false)

const sseConnected = ref(false)
const onlineDeviceCount = ref(0)
const totalDeviceCount = ref(50)
const openAlertCount = ref(0)

const pipeline = ref<PipelineMetrics | null>(null)
const oeeSummary = ref<OeeSummaryResponse | null>(null)
const oeeTrend = ref<OeeTrendResponse | null>(null)
const liveAlerts = ref<AlertEvent[]>([])
const telemetryHighlights = ref<LiveTelemetry[]>([])

const gaugeChartEl = ref<HTMLDivElement | null>(null)
const trendChartEl = ref<HTMLDivElement | null>(null)
let gaugeChart: echarts.ECharts | null = null
let trendChart: echarts.ECharts | null = null
let eventSource: EventSource | null = null
let pollTimer: number | null = null

const onlineRateText = computed(() => {
  if (totalDeviceCount.value <= 0) return '0.0%'
  return `${((onlineDeviceCount.value / totalDeviceCount.value) * 100).toFixed(1)}%`
})

function pct(val?: number): string {
  if (val === undefined || val === null || Number.isNaN(val)) return '0.0%'
  return `${(val * 100).toFixed(1)}%`
}

function toPercentNum(val?: number): number {
  if (!val || Number.isNaN(val)) return 0
  return Math.round(val * 1000) / 10
}

function severityTagType(severity: string): 'danger' | 'warning' | 'info' {
  if (severity === 'CRITICAL') return 'danger'
  if (severity === 'WARNING') return 'warning'
  return 'info'
}

function statusTagType(status: string): 'success' | 'danger' | 'info' | 'warning' {
  if (status === 'RUNNING') return 'success'
  if (status === 'FAULT') return 'danger'
  if (status === 'STOPPED') return 'info'
  return 'warning'
}

function formatDateTime(raw?: string | null): string {
  if (!raw) return '-'
  return raw.replace('T', ' ').slice(0, 19)
}

function renderGaugeChart() {
  if (!gaugeChartEl.value) return
  if (!gaugeChart) {
    gaugeChart = echarts.init(gaugeChartEl.value)
  }
  const oeePercent = toPercentNum(oeeSummary.value?.oee)
  gaugeChart.setOption({
    backgroundColor: 'transparent',
    series: [
      {
        type: 'gauge',
        startAngle: 205,
        endAngle: -25,
        min: 0,
        max: 100,
        progress: { show: true, width: 16, roundCap: true },
        axisLine: { lineStyle: { width: 16, color: [[1, '#1e293b']] } },
        pointer: { itemStyle: { color: '#38bdf8' } },
        axisTick: { show: false },
        splitLine: { length: 10, lineStyle: { width: 2, color: '#475569' } },
        axisLabel: { distance: 22, color: '#94a3b8', fontSize: 11 },
        title: { offsetCenter: [0, '68%'], color: '#94a3b8', fontSize: 13 },
        detail: {
          valueAnimation: true,
          fontSize: 32,
          fontWeight: 700,
          color: '#f8fafc',
          offsetCenter: [0, '35%'],
          formatter: '{value}%'
        },
        itemStyle: {
          color: oeePercent >= 80 ? '#22c55e' : oeePercent >= 60 ? '#f59e0b' : '#ef4444'
        },
        data: [{ value: oeePercent, name: '综合 OEE' }]
      }
    ]
  })
}

function renderTrendChart() {
  if (!trendChartEl.value) return
  if (!trendChart) {
    trendChart = echarts.init(trendChartEl.value)
  }
  const points = oeeTrend.value?.points ?? []
  const labels = points.map((p) => {
    const d = new Date(p.windowStart)
    return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  })

  trendChart.setOption({
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis', valueFormatter: (v: unknown) => `${v}%` },
    legend: {
      data: ['OEE', '时间开动率 A', '性能开动率 P', '良品率 Q'],
      textStyle: { color: '#cbd5e1' },
      top: 0
    },
    grid: { left: 48, right: 20, top: 38, bottom: 28 },
    xAxis: {
      type: 'category',
      data: labels,
      axisLine: { lineStyle: { color: '#334155' } },
      axisLabel: { color: '#94a3b8' }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      axisLabel: { color: '#94a3b8', formatter: '{value}%' },
      splitLine: { lineStyle: { color: 'rgba(51,65,85,0.45)' } }
    },
    series: [
      {
        name: 'OEE',
        type: 'line',
        smooth: true,
        lineStyle: { width: 3, color: '#22c55e' },
        itemStyle: { color: '#22c55e' },
        areaStyle: { color: 'rgba(34, 197, 94, 0.12)' },
        data: points.map((p) => toPercentNum(p.oee))
      },
      {
        name: '时间开动率 A',
        type: 'line',
        smooth: true,
        lineStyle: { width: 2, color: '#38bdf8' },
        itemStyle: { color: '#38bdf8' },
        data: points.map((p) => toPercentNum(p.availability))
      },
      {
        name: '性能开动率 P',
        type: 'line',
        smooth: true,
        lineStyle: { width: 2, color: '#a855f7' },
        itemStyle: { color: '#a855f7' },
        data: points.map((p) => toPercentNum(p.performance))
      },
      {
        name: '良品率 Q',
        type: 'line',
        smooth: true,
        lineStyle: { width: 2, color: '#f59e0b' },
        itemStyle: { color: '#f59e0b' },
        data: points.map((p) => toPercentNum(p.quality))
      }
    ]
  })
}

async function loadTrend() {
  if (!trendDeviceId.value) return
  try {
    const bucket = selectedHours.value <= 2 ? 1 : selectedHours.value <= 8 ? 5 : 15
    oeeTrend.value = await api.getOeeTrend(trendDeviceId.value, selectedHours.value, bucket)
    renderTrendChart()
  } catch (err) {
    console.error('加载 OEE 趋势失败', err)
  }
}

async function refreshOeeAndTrend() {
  loading.value = true
  try {
    const summary = await api.getOeeSummary(selectedLine.value, selectedHours.value)
    oeeSummary.value = summary
    totalDeviceCount.value = summary.totalDeviceCount || totalDeviceCount.value
    if (summary.devices.length > 0 && !summary.devices.some((d) => d.deviceId === trendDeviceId.value)) {
      const firstActive = summary.devices.find((d) => d.hasData) || summary.devices[0]
      trendDeviceId.value = firstActive.deviceId
    }
    renderGaugeChart()
    await loadTrend()
  } catch (err) {
    ElMessage.error((err as Error).message || '查询 OEE 失败')
  } finally {
    loading.value = false
  }
}

async function refreshPipeline() {
  try {
    const m = await api.getPipelineMetrics()
    pipeline.value = m
    onlineDeviceCount.value = m.onlineDeviceCount
  } catch {
    // ignore transient poll error
  }
}

async function refreshAll() {
  await Promise.all([refreshOeeAndTrend(), refreshPipeline()])
}

async function quickAck(item: AlertEvent) {
  try {
    const updated = await api.ackAlert(item.id, 'dashboard-operator', '产线大屏快速确认')
    const idx = liveAlerts.value.findIndex((a) => a.id === item.id)
    if (idx !== -1) {
      liveAlerts.value[idx] = updated
    }
    openAlertCount.value = Math.max(0, openAlertCount.value - 1)
    ElMessage.success(`告警 #${item.id} 已确认`)
  } catch (err) {
    ElMessage.error((err as Error).message || '确认告警失败')
  }
}

function connectSse() {
  if (eventSource) {
    eventSource.close()
  }
  eventSource = new EventSource('/api/stream/dashboard')

  eventSource.onopen = () => {
    sseConnected.value = true
  }

  eventSource.addEventListener('snapshot', (ev: MessageEvent) => {
    sseConnected.value = true
    const data = JSON.parse(ev.data)
    onlineDeviceCount.value = data.onlineDeviceCount ?? 0
    totalDeviceCount.value = data.totalDeviceCount ?? totalDeviceCount.value
    openAlertCount.value = data.openAlertCount ?? 0
    if (Array.isArray(data.recentAlerts)) {
      liveAlerts.value = data.recentAlerts
    }
    if (Array.isArray(data.telemetryHighlights)) {
      telemetryHighlights.value = data.telemetryHighlights
    }
  })

  eventSource.addEventListener('telemetry', (ev: MessageEvent) => {
    const data = JSON.parse(ev.data)
    onlineDeviceCount.value = data.onlineDeviceCount ?? onlineDeviceCount.value
    totalDeviceCount.value = data.totalDeviceCount ?? totalDeviceCount.value
    openAlertCount.value = data.openAlertCount ?? openAlertCount.value
    if (Array.isArray(data.telemetryHighlights) && data.telemetryHighlights.length > 0) {
      telemetryHighlights.value = data.telemetryHighlights
    }
  })

  eventSource.addEventListener('alert', (ev: MessageEvent) => {
    const data = JSON.parse(ev.data)
    if (data.alert) {
      const existingIdx = liveAlerts.value.findIndex((a) => a.id === data.alert.id)
      if (existingIdx >= 0) {
        liveAlerts.value[existingIdx] = data.alert
      } else {
        liveAlerts.value.unshift(data.alert)
        if (liveAlerts.value.length > 25) {
          liveAlerts.value.pop()
        }
      }
    }
    if (typeof data.openAlertCount === 'number') {
      openAlertCount.value = data.openAlertCount
    }
  })

  eventSource.onerror = () => {
    sseConnected.value = false
  }
}

function handleResize() {
  gaugeChart?.resize()
  trendChart?.resize()
}

onMounted(async () => {
  await refreshAll()
  connectSse()
  pollTimer = window.setInterval(refreshPipeline, 5000)
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  if (pollTimer !== null) {
    clearInterval(pollTimer)
  }
  window.removeEventListener('resize', handleResize)
  gaugeChart?.dispose()
  trendChart?.dispose()
})
</script>

<style scoped>
.dashboard-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.charts-grid {
  display: grid;
  grid-template-columns: 420px minmax(0, 1fr);
  gap: 18px;
}

.bottom-grid {
  display: grid;
  grid-template-columns: 1.25fr 1fr;
  gap: 18px;
}

@media (max-width: 1120px) {
  .charts-grid,
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}

.muted-meta {
  font-size: 12px;
  color: var(--fp-muted);
  font-weight: 400;
}

.apq-bars {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 8px;
}

.apq-row {
  display: grid;
  grid-template-columns: 112px 1fr;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  color: #cbd5e1;
}

.output-summary {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--fp-muted);
  padding-top: 8px;
  border-top: 1px dashed var(--fp-border);
}

.alert-stream-list {
  max-height: 320px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.alert-row {
  background: rgba(15, 23, 42, 0.72);
  border: 1px solid var(--fp-border);
  border-left: 4px solid #38bdf8;
  border-radius: 8px;
  padding: 10px 12px;
}

.alert-row.critical {
  border-left-color: #ef4444;
}

.alert-row.warning {
  border-left-color: #f59e0b;
}

.alert-row.acked {
  opacity: 0.65;
}

.alert-row-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.alert-row-tags,
.alert-row-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.device-tag {
  font-size: 12px;
  color: #38bdf8;
  font-weight: 600;
}

.rule-title {
  font-size: 13px;
  font-weight: 600;
  color: #f1f5f9;
}

.time-text {
  font-size: 12px;
  color: var(--fp-muted);
}

.alert-row-msg {
  font-size: 12px;
  color: #cbd5e1;
  margin-top: 6px;
}

.link-more {
  font-size: 12px;
  color: #38bdf8;
  text-decoration: none;
}
</style>
