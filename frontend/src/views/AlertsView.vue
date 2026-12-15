<template>
  <div class="alerts-page">
    <!-- 动态告警规则管理 -->
    <section class="fp-card">
      <div class="fp-section-title">
        <span>动态告警规则配置（变更即时同步刷新本地缓存）</span>
        <div class="actions">
          <el-button size="small" plain @click="loadRules">刷新规则</el-button>
          <el-button size="small" type="primary" @click="openCreateDialog">+ 新建规则</el-button>
        </div>
      </div>

      <el-table :data="rules" size="small" v-loading="rulesLoading">
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="ruleName" label="规则名称" min-width="170" />
        <el-table-column label="作用域" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">
              {{ row.scopeType === 'LINE' ? `产线 ${row.lineCode}` : `设备 ${row.deviceId}` }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="触发条件" width="170">
          <template #default="{ row }">
            <span class="fp-mono">{{ row.metricName }} {{ row.operator }} {{ row.threshold }}</span>
          </template>
        </el-table-column>
        <el-table-column label="连续/静默" width="130">
          <template #default="{ row }">
            连续 {{ row.consecutiveCount }} 次 / {{ row.cooldownSeconds }}s
          </template>
        </el-table-column>
        <el-table-column label="级别" width="100">
          <template #default="{ row }">
            <el-tag :type="severityTagType(row.severity)" size="small" effect="dark">{{ row.severity }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用状态" width="95">
          <template #default="{ row }">
            <el-switch :model-value="row.enabled" @change="(v: string | number | boolean) => handleToggleRule(row, Boolean(v))" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="145" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openEditDialog(row)">编辑</el-button>
            <el-popconfirm title="确认删除此告警规则？" @confirm="handleDeleteRule(row.id)">
              <template #reference>
                <el-button link type="danger" size="small">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- 历史告警事件中心 -->
    <section class="fp-card">
      <div class="fp-section-title">
        <span>告警事件中心（MySQL 持久化 + 一键人工 ACK）</span>
        <div class="actions">
          <el-select v-model="alertStatusFilter" size="small" style="width: 120px" @change="loadAlerts">
            <el-option value="" label="全部状态" />
            <el-option value="OPEN" label="未确认 OPEN" />
            <el-option value="ACKED" label="已确认 ACKED" />
          </el-select>
          <el-input
            v-model="alertDeviceFilter"
            size="small"
            style="width: 150px"
            placeholder="按设备ID筛选"
            clearable
            @change="loadAlerts"
          />
          <el-button size="small" plain @click="loadAlerts">刷新告警</el-button>
        </div>
      </div>

      <el-table :data="alerts" size="small" v-loading="alertsLoading" max-height="420">
        <el-table-column prop="id" label="ID" width="65" />
        <el-table-column label="级别" width="95">
          <template #default="{ row }">
            <el-tag :type="severityTagType(row.severity)" size="small" effect="dark">{{ row.severity }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="设备 / 产线" width="140">
          <template #default="{ row }">
            <span class="fp-mono">{{ row.deviceId }}</span> ({{ row.lineCode }})
          </template>
        </el-table-column>
        <el-table-column prop="ruleName" label="命中规则" min-width="150" />
        <el-table-column label="实测 / 阈值" width="140">
          <template #default="{ row }">
            <span class="fp-mono">{{ row.metricName }}={{ row.metricValue }} / {{ row.threshold }}</span>
          </template>
        </el-table-column>
        <el-table-column label="触发时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.triggeredAt) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 'OPEN' ? 'danger' : 'success'" size="small">
              {{ row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="确认信息" min-width="160">
          <template #default="{ row }">
            <span v-if="row.status === 'ACKED'" style="font-size: 12px; color: #94a3b8">
              {{ row.ackedBy }} · {{ row.ackNote || '-' }}
            </span>
            <span v-else style="font-size: 12px; color: #64748b">待人工确认</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'OPEN'"
              type="warning"
              size="small"
              plain
              @click="handleAck(row)"
            >
              ACK 确认
            </el-button>
            <span v-else style="font-size: 12px; color: #22c55e">已完成</span>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- 新增/编辑规则弹窗 -->
    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑告警规则' : '新建告警规则'" width="520px">
      <el-form :model="form" label-width="110px" size="default">
        <el-form-item label="规则名称">
          <el-input v-model="form.ruleName" placeholder="如：A线主轴高温告警" />
        </el-form-item>
        <el-form-item label="作用范围">
          <el-radio-group v-model="form.scopeType">
            <el-radio value="LINE">按产线 (LINE)</el-radio>
            <el-radio value="DEVICE">按单设备 (DEVICE)</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.scopeType === 'LINE'" label="产线编码">
          <el-select v-model="form.lineCode" style="width: 100%">
            <el-option value="LINE-A" label="LINE-A" />
            <el-option value="LINE-B" label="LINE-B" />
            <el-option value="LINE-C" label="LINE-C" />
          </el-select>
        </el-form-item>
        <el-form-item v-else label="设备编码">
          <el-input v-model="form.deviceId" placeholder="如：DEV-001" />
        </el-form-item>
        <el-form-item label="监控指标">
          <el-select v-model="form.metricName" style="width: 100%">
            <el-option value="temperature" label="温度 (temperature)" />
            <el-option value="vibration" label="振动 (vibration)" />
            <el-option value="rpm" label="转速 (rpm)" />
          </el-select>
        </el-form-item>
        <el-form-item label="判断条件">
          <div style="display: flex; gap: 8px; width: 100%">
            <el-select v-model="form.operator" style="width: 100px">
              <el-option value=">" label=">" />
              <el-option value=">=" label=">=" />
              <el-option value="<" label="<" />
              <el-option value="<=" label="<=" />
            </el-select>
            <el-input-number v-model="form.threshold" :precision="2" :step="1" style="flex: 1" />
          </div>
        </el-form-item>
        <el-form-item label="连续触发次数">
          <el-input-number v-model="form.consecutiveCount" :min="1" :max="50" />
        </el-form-item>
        <el-form-item label="静默期 (秒)">
          <el-input-number v-model="form.cooldownSeconds" :min="0" :max="86400" :step="10" />
        </el-form-item>
        <el-form-item label="告警级别">
          <el-select v-model="form.severity" style="width: 100%">
            <el-option value="INFO" label="INFO" />
            <el-option value="WARNING" label="WARNING" />
            <el-option value="CRITICAL" label="CRITICAL" />
          </el-select>
        </el-form-item>
        <el-form-item label="立即启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveRule">保存并刷新缓存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, type AlertEvent, type AlertRule, type AlertRulePayload } from '@/api/client'

const rules = ref<AlertRule[]>([])
const alerts = ref<AlertEvent[]>([])
const rulesLoading = ref(false)
const alertsLoading = ref(false)
const alertStatusFilter = ref('')
const alertDeviceFilter = ref('')

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const saving = ref(false)

const form = reactive<AlertRulePayload>({
  ruleName: '',
  scopeType: 'LINE',
  lineCode: 'LINE-A',
  deviceId: null,
  metricName: 'temperature',
  operator: '>',
  threshold: 85,
  consecutiveCount: 3,
  cooldownSeconds: 60,
  severity: 'WARNING',
  enabled: true
})

function severityTagType(severity: string): 'danger' | 'warning' | 'info' {
  if (severity === 'CRITICAL') return 'danger'
  if (severity === 'WARNING') return 'warning'
  return 'info'
}

function formatDateTime(raw?: string | null): string {
  if (!raw) return '-'
  return raw.replace('T', ' ').slice(0, 19)
}

async function loadRules() {
  rulesLoading.value = true
  try {
    rules.value = await api.listRules()
  } catch (err) {
    ElMessage.error((err as Error).message || '加载告警规则失败')
  } finally {
    rulesLoading.value = false
  }
}

async function loadAlerts() {
  alertsLoading.value = true
  try {
    alerts.value = await api.listAlerts({
      status: alertStatusFilter.value || undefined,
      deviceId: alertDeviceFilter.value.trim() || undefined,
      limit: 150
    })
  } catch (err) {
    ElMessage.error((err as Error).message || '加载告警事件失败')
  } finally {
    alertsLoading.value = false
  }
}

function openCreateDialog() {
  editingId.value = null
  Object.assign(form, {
    ruleName: '',
    scopeType: 'LINE',
    lineCode: 'LINE-A',
    deviceId: null,
    metricName: 'temperature',
    operator: '>',
    threshold: 85,
    consecutiveCount: 3,
    cooldownSeconds: 60,
    severity: 'WARNING',
    enabled: true
  })
  dialogVisible.value = true
}

function openEditDialog(row: AlertRule) {
  editingId.value = row.id
  Object.assign(form, {
    ruleName: row.ruleName,
    scopeType: row.scopeType,
    lineCode: row.lineCode || 'LINE-A',
    deviceId: row.deviceId,
    metricName: row.metricName,
    operator: row.operator,
    threshold: Number(row.threshold),
    consecutiveCount: row.consecutiveCount,
    cooldownSeconds: row.cooldownSeconds,
    severity: row.severity,
    enabled: row.enabled
  })
  dialogVisible.value = true
}

async function saveRule() {
  saving.value = true
  try {
    const payload: AlertRulePayload = {
      ...form,
      lineCode: form.scopeType === 'LINE' ? form.lineCode : null,
      deviceId: form.scopeType === 'DEVICE' ? form.deviceId : null
    }
    if (editingId.value) {
      await api.updateRule(editingId.value, payload)
      ElMessage.success('规则更新成功，后端缓存已同步刷新')
    } else {
      await api.createRule(payload)
      ElMessage.success('规则创建成功，后端缓存已同步刷新')
    }
    dialogVisible.value = false
    await loadRules()
  } catch (err) {
    ElMessage.error((err as Error).message || '保存规则失败')
  } finally {
    saving.value = false
  }
}

async function handleToggleRule(row: AlertRule, enabled: boolean) {
  try {
    await api.toggleRule(row.id, enabled)
    row.enabled = enabled
    ElMessage.success(`规则 #${row.id} 已${enabled ? '启用' : '停用'}`)
  } catch (err) {
    ElMessage.error((err as Error).message || '切换状态失败')
  }
}

async function handleDeleteRule(id: number) {
  try {
    await api.deleteRule(id)
    ElMessage.success(`规则 #${id} 已删除`)
    await loadRules()
  } catch (err) {
    ElMessage.error((err as Error).message || '删除失败')
  }
}

async function handleAck(row: AlertEvent) {
  try {
    const { value } = await ElMessageBox.prompt('请输入现场处置备注（可选）', `确认告警 #${row.id}`, {
      confirmButtonText: '确认 ACK',
      cancelButtonText: '取消',
      inputValue: '现场巡检已处置'
    })
    await api.ackAlert(row.id, 'shift-supervisor', value || '现场巡检已处置')
    ElMessage.success(`告警 #${row.id} 已确认`)
    await loadAlerts()
  } catch {
    // cancelled
  }
}

onMounted(async () => {
  await Promise.all([loadRules(), loadAlerts()])
})
</script>

<style scoped>
.alerts-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
