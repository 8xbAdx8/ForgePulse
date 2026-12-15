<template>
  <div class="devices-page">
    <!-- 左侧设备台账列表 -->
    <div class="fp-card device-list-panel">
      <div class="fp-section-title">
        <span>工业设备台账（{{ filteredDevices.length }} 台）</span>
        <el-button size="small" plain @click="loadDevices">刷新</el-button>
      </div>

      <div class="filter-bar">
        <el-select v-model="lineFilter" size="small" style="width: 115px" @change="loadDevices">
          <el-option value="" label="全部产线" />
          <el-option value="LINE-A" label="LINE-A" />
          <el-option value="LINE-B" label="LINE-B" />
          <el-option value="LINE-C" label="LINE-C" />
        </el-select>
        <el-input v-model="keyword" size="small" placeholder="搜索设备编码/名称" clearable />
      </div>

      <el-table
        :data="filteredDevices"
        size="small"
        height="640"
        highlight-current-row
        :row-key="(r: DeviceSummary) => r.deviceId"
        @row-click="selectDevice"
      >
        <el-table-column label="设备" min-width="145">
          <template #default="{ row }">
            <div class="dev-cell">
              <span class="fp-pulse-dot" :class="row.online ? 'online' : 'offline'" />
              <div>
                <div class="fp-mono dev-id">{{ row.deviceId }}</div>
                <div class="dev-name">{{ row.deviceName }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="lineCode" label="产线" width="76" />
        <el-table-column label="影子状态" width="84">
          <template #default="{ row }">
            <el-tag :type="row.shadowSynced ? 'success' : 'warning'" size="small" effect="plain">
              {{ row.shadowSynced ? '已同步' : '待同步' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 右侧单设备监控曲线 + 影子反向控制 -->
    <div class="device-detail-panel" v-if="activeDevice">
      <div class="fp-card">
        <div class="detail-header">
          <div>
            <div class="detail-title">
              <span class="fp-pulse-dot" :class="activeDevice.online ? 'online' : 'offline'" />
              <span class="fp-mono">{{ activeDevice.deviceId }}</span>
              <span>{{ activeDevice.deviceName }}</span>
              <el-tag size="small" effect="dark">{{ activeDevice.lineCode }}</el-tag>
              <el-tag size="small" type="info">{{ activeDevice.deviceType }}</el-tag>
            </div>
            <div class="detail-sub">
              理论节拍：{{ activeDevice.idealCycleTimeSec }}s/件 ·
              在线状态：{{ activeDevice.online ? '在线（Redis 心跳有效）' : '离线' }} ·
              影子同步：{{ activeDevice.shadowSynced ? '期望态与实际态一致' : '存在未执行期望态，设备上线将自动同步' }}
            </div>
          </div>

          <!-- 反向控制指令区 -->
          <div class="command-controls">
            <el-button type="success" size="small" :loading="sending" @click="sendCmd('START')">
              一键启动 START
            </el-button>
            <el-button type="danger" size="small" :loading="sending" @click="sendCmd('STOP')">
              紧急停机 STOP
            </el-button>
            <div class="rpm-control">
              <el-input-number v-model="targetRpm" :min="100" :max="6000" :step="100" size="small" style="width: 120px" />
              <el-button type="primary" size="small" :loading="sending" @click="sendCmd('SET_RPM')">
                下发调速
              </el-button>
            </div>
          </div>
        </div>

        <!-- 期望态 vs 实际态对比 -->
        <div class="shadow-compare">
          <div class="shadow-box desired">
            <div class="shadow-box-head">
              <span>期望态 (Desired State)</span>
              <el-tag size="small" type="primary">v{{ activeDevice.desiredVersion }}</el-tag>
            </div>
            <pre class="fp-mono shadow-json">{{ prettyJson(activeDevice.desiredState) }}</pre>
          </div>
          <div class="shadow-box reported">
            <div class="shadow-box-head">
              <span>实际回执态 (Reported State)</span>
              <el-tag size="small" :type="activeDevice.shadowSynced ? 'success' : 'warning'">
                v{{ activeDevice.reportedVersion }}
              </el-tag>
            </div>
            <pre class="fp-mono shadow-json">{{ prettyJson(activeDevice.reportedState) }}</pre>
          </div>
        </div>
      </div>

      <!-- TDengine 实时温振曲线 -->
      <div class="fp-card">
        <div class="fp-section-title">
          <span>TDengine 实时温度与振动曲线（{{ activeDevice.deviceId }}）</span>
          <div class="chart-toolbar">
            <el-select v-model="telemetryMinutes" size="small" style="width: 120px" @change="loadTelemetry">
              <el-option :value="10" label="近 10 分钟" />
              <el-option :value="30" label="近 30 分钟" />
              <el-option :value="120" label="近 2 小时" />
            </el-select>
            <el-button size="small" plain @click="loadTelemetry">刷新曲线</el-button>
          </div>
        </div>
        <div ref="telemetryChartEl" style="height: 360px; width: 100%" />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { api, type DeviceSummary, type TelemetryPoint } from '@/api/client'

const devices = ref<DeviceSummary[]>([])
const lineFilter = ref('')
const keyword = ref('')
const activeDevice = ref<DeviceSummary | null>(null)
const targetRpm = ref(1800)
const sending = ref(false)
const telemetryMinutes = ref(30)
const telemetryPoints = ref<TelemetryPoint[]>([])

const telemetryChartEl = ref<HTMLDivElement | null>(null)
let telemetryChart: echarts.ECharts | null = null
let refreshTimer: number | null = null

const filteredDevices = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return devices.value
  return devices.value.filter(
    (d) => d.deviceId.toLowerCase().includes(kw) || d.deviceName.toLowerCase().includes(kw)
  )
})

function prettyJson(raw: string | null): string {
  if (!raw) return '{}'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

function renderTelemetryChart() {
  if (!telemetryChartEl.value) return
  if (!telemetryChart) {
    telemetryChart = echarts.init(telemetryChartEl.value)
  }
  const pts = telemetryPoints.value
  const times = pts.map((p) => {
    const d = new Date(p.ts)
    return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}:${String(d.getSeconds()).padStart(2, '0')}`
  })

  telemetryChart.setOption({
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    legend: {
      data: ['温度 (°C)', '振动 (mm/s)', '转速 (RPM/100)'],
      textStyle: { color: '#cbd5e1' }
    },
    grid: { left: 52, right: 56, top: 38, bottom: 28 },
    xAxis: {
      type: 'category',
      data: times,
      axisLine: { lineStyle: { color: '#334155' } },
      axisLabel: { color: '#94a3b8' }
    },
    yAxis: [
      {
        type: 'value',
        name: '温度 (°C)',
        nameTextStyle: { color: '#94a3b8' },
        axisLabel: { color: '#94a3b8' },
        splitLine: { lineStyle: { color: 'rgba(51,65,85,0.4)' } }
      },
      {
        type: 'value',
        name: '振动 (mm/s)',
        nameTextStyle: { color: '#94a3b8' },
        axisLabel: { color: '#94a3b8' },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        name: '温度 (°C)',
        type: 'line',
        yAxisIndex: 0,
        smooth: true,
        showSymbol: false,
        lineStyle: { width: 2.5, color: '#ef4444' },
        itemStyle: { color: '#ef4444' },
        data: pts.map((p) => Number(p.temperature.toFixed(2)))
      },
      {
        name: '振动 (mm/s)',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        showSymbol: false,
        lineStyle: { width: 2, color: '#38bdf8' },
        itemStyle: { color: '#38bdf8' },
        data: pts.map((p) => Number(p.vibration.toFixed(3)))
      },
      {
        name: '转速 (RPM/100)',
        type: 'line',
        yAxisIndex: 0,
        smooth: true,
        showSymbol: false,
        lineStyle: { width: 1.5, type: 'dashed', color: '#22c55e' },
        itemStyle: { color: '#22c55e' },
        data: pts.map((p) => Number((p.rpm / 100).toFixed(2)))
      }
    ]
  })
}

async function loadDevices() {
  try {
    const list = await api.listDevices(lineFilter.value || undefined)
    devices.value = list
    if (!activeDevice.value && list.length > 0) {
      activeDevice.value = list[0]
      await nextTick()
      await loadTelemetry()
    } else if (activeDevice.value) {
      const refreshed = list.find((d) => d.deviceId === activeDevice.value?.deviceId)
      if (refreshed) activeDevice.value = refreshed
    }
  } catch (err) {
    ElMessage.error((err as Error).message || '加载设备列表失败')
  }
}

async function selectDevice(row: DeviceSummary) {
  activeDevice.value = row
  await nextTick()
  await loadTelemetry()
}

async function loadTelemetry() {
  if (!activeDevice.value) return
  try {
    telemetryPoints.value = await api.getDeviceTelemetry(
      activeDevice.value.deviceId,
      telemetryMinutes.value,
      120
    )
    renderTelemetryChart()
  } catch {
    // ignore transient error
  }
}

async function sendCmd(action: 'START' | 'STOP' | 'SET_RPM') {
  if (!activeDevice.value) return
  sending.value = true
  try {
    const res = await api.sendDeviceCommand(
      activeDevice.value.deviceId,
      action === 'SET_RPM' ? { action, targetRpm: targetRpm.value } : { action }
    )
    ElMessage.success(
      `已下发 ${action} 指令 (${res.commandId})，期望版本 v${res.desiredVersion}`
    )
    // 立即刷新设备影子，1 秒后再刷一次捕获模拟器回执
    await refreshActiveDevice()
    window.setTimeout(async () => {
      await refreshActiveDevice()
      await loadTelemetry()
    }, 1000)
  } catch (err) {
    ElMessage.error((err as Error).message || '下发指令失败')
  } finally {
    sending.value = false
  }
}

async function refreshActiveDevice() {
  if (!activeDevice.value) return
  try {
    const updated = await api.getDevice(activeDevice.value.deviceId)
    activeDevice.value = updated
    const idx = devices.value.findIndex((d) => d.deviceId === updated.deviceId)
    if (idx >= 0) devices.value[idx] = updated
  } catch {
    // ignore
  }
}

function handleResize() {
  telemetryChart?.resize()
}

onMounted(async () => {
  await loadDevices()
  refreshTimer = window.setInterval(async () => {
    await refreshActiveDevice()
    await loadTelemetry()
  }, 3500)
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  if (refreshTimer !== null) clearInterval(refreshTimer)
  window.removeEventListener('resize', handleResize)
  telemetryChart?.dispose()
})
</script>

<style scoped>
.devices-page {
  display: grid;
  grid-template-columns: 360px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

@media (max-width: 1120px) {
  .devices-page {
    grid-template-columns: 1fr;
  }
}

.filter-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.dev-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dev-id {
  font-size: 13px;
  font-weight: 600;
  color: #f8fafc;
}

.dev-name {
  font-size: 11px;
  color: var(--fp-muted);
}

.device-detail-panel {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.detail-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 14px;
  margin-bottom: 16px;
}

.detail-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 17px;
  font-weight: 700;
}

.detail-sub {
  font-size: 12px;
  color: var(--fp-muted);
  margin-top: 6px;
}

.command-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.rpm-control {
  display: flex;
  align-items: center;
  gap: 6px;
}

.shadow-compare {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

@media (max-width: 820px) {
  .shadow-compare {
    grid-template-columns: 1fr;
  }
}

.shadow-box {
  background: rgba(11, 17, 32, 0.78);
  border: 1px solid var(--fp-border);
  border-radius: 10px;
  padding: 12px;
}

.shadow-box.desired {
  border-top: 3px solid #38bdf8;
}

.shadow-box.reported {
  border-top: 3px solid #22c55e;
}

.shadow-box-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 8px;
}

.shadow-json {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: #cbd5e1;
  overflow-x: auto;
  max-height: 170px;
}

.chart-toolbar {
  display: flex;
  gap: 8px;
  align-items: center;
}
</style>
