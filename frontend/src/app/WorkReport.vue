<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, formatDate, post, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import {
  DataTable, PageHeader, UiButton, UiInput, UiPanel, UiSelect, UiTag
} from '../shared/ui'

const scannerCode = ref('')
const selectedOpId = ref('')
const notice = ref('')
const formError = ref('')
const submitting = ref(false)

const opsLoad = useLoad([], async () => {
  const res = await request('/production/ops')
  return Array.isArray(res) ? res : (res?.items || [])
})
const downtimeLoad = useLoad([], async () => {
  const res = await request('/production/downtime')
  return Array.isArray(res) ? res : (res?.items || [])
})

const recentReports = ref([])

const filteredOps = computed(() => {
  const q = scannerCode.value.trim().toLowerCase()
  if (!q) return opsLoad.data.value
  return opsLoad.data.value.filter(op =>
    [op.opCode, op.planNo, op.opName, op.productCode, String(op.id)]
      .some(v => v && String(v).toLowerCase().includes(q))
  )
})

const selectedOp = computed(() =>
  opsLoad.data.value.find(op => String(op.id) === String(selectedOpId.value)) || null
)

const reportForm = reactive({
  goodQty: 0,
  scrapQty: 0,
  reworkQty: 0,
  downtimeReason: '',
  downtimeMinutes: 0,
  note: '',
  createQualityTicket: false
})

function handleScanEnter() {
  if (filteredOps.value.length === 1) {
    selectedOpId.value = String(filteredOps.value[0].id)
  }
}

async function submitReport() {
  if (!selectedOp.value) {
    formError.value = '请先扫描或选择要报工的工序任务。'
    return
  }
  submitting.value = true
  formError.value = ''
  notice.value = ''
  try {
    const payload = {
      opId: selectedOp.value.id,
      goodQty: Number(reportForm.goodQty || 0),
      scrapQty: Number(reportForm.scrapQty || 0),
      reworkQty: Number(reportForm.reworkQty || 0),
      downtimeReason: reportForm.downtimeReason.trim() || null,
      downtimeMinutes: Number(reportForm.downtimeMinutes || 0),
      note: reportForm.note.trim() || null,
      createQualityTicket: Boolean(Number(reportForm.scrapQty) > 0 && reportForm.createQualityTicket)
    }
    const created = await post('/production/reports', payload)
    recentReports.value.unshift({
      id: created?.id || Date.now(),
      planNo: selectedOp.value.planNo,
      opName: selectedOp.value.opName,
      goodQty: payload.goodQty,
      scrapQty: payload.scrapQty,
      reworkQty: payload.reworkQty,
      downtimeMinutes: payload.downtimeMinutes,
      createdAt: created?.createdAt || new Date().toISOString()
    })
    Object.assign(reportForm, {
      goodQty: 0, scrapQty: 0, reworkQty: 0, downtimeReason: '', downtimeMinutes: 0, note: '', createQualityTicket: false
    })
    notice.value = '报工记录已提交。'
    await Promise.all([opsLoad.load(), downtimeLoad.load()])
  } catch (e) {
    formError.value = errorMessage(e)
  } finally {
    submitting.value = false
  }
}

// Standalone downtime log
const dtForm = reactive({ workCenterId: '', reason: '', minutes: 15, note: '' })
const dtPending = ref(false)
const dtError = ref('')

async function submitDowntime() {
  if (!dtForm.reason.trim() || !dtForm.minutes) {
    dtError.value = '请填写停机原因与时长。'
    return
  }
  dtPending.value = true
  dtError.value = ''
  try {
    await post('/production/downtime', {
      workCenterId: dtForm.workCenterId ? Number(dtForm.workCenterId) : (selectedOp.value?.workCenterId || null),
      opId: selectedOp.value?.id || null,
      reason: dtForm.reason.trim(),
      minutes: Number(dtForm.minutes),
      note: dtForm.note.trim() || null
    })
    Object.assign(dtForm, { workCenterId: '', reason: '', minutes: 15, note: '' })
    notice.value = '停机记录已登记。'
    await downtimeLoad.load()
  } catch (e) {
    dtError.value = errorMessage(e)
  } finally {
    dtPending.value = false
  }
}

const reportColumns = [
  { key: 'planNo', label: '计划单号', width: 140 },
  { key: 'opName', label: '工序', minWidth: 120 },
  { key: 'goodQty', label: '良品', width: 80, align: 'right' },
  { key: 'scrapQty', label: '报废', width: 80, align: 'right' },
  { key: 'reworkQty', label: '返工', width: 80, align: 'right' },
  { key: 'downtimeMinutes', label: '停机(分)', width: 90, align: 'right' },
  { key: 'createdAt', label: '提交时间', width: 150, format: v => formatDate(v, true) }
]

const dtColumns = [
  { key: 'workCenterName', label: '工作中心', width: 140 },
  { key: 'reason', label: '停机原因', minWidth: 150 },
  { key: 'minutes', label: '时长(分)', width: 90, align: 'right' },
  { key: 'createdAt', label: '登记时间', width: 150, format: v => formatDate(v, true) }
]

const opSelectOptions = computed(() =>
  filteredOps.value.map(op => ({
    value: String(op.id),
    label: `${op.planNo || ('#' + op.planId)} · ${op.opName} (${op.workCenterName || '未分配'})`
  }))
)

onMounted(() => {
  opsLoad.load()
  downtimeLoad.load()
})
</script>

<template>
  <PageHeader title="现场报工" description="支持扫码枪与平板快速选择工序，登记良品、报废、返工及停机记录。" />

  <p v-if="notice" class="notice">{{ notice }}</p>

  <div class="report-layout">
    <UiPanel title="工序扫码与报工登记">
      <form class="form-stack" @submit.prevent="submitReport">
        <p v-if="formError" class="notice error">{{ formError }}</p>
        <UiInput
          v-model="scannerCode"
          label="扫码枪 / 工序快速检索"
          icon="search"
          placeholder="扫描工序条码或输入计划单号后回车"
          @keydown.enter.prevent="handleScanEnter"
        />
        <UiSelect
          v-model="selectedOpId"
          label="当前报工工序 *"
          :options="opSelectOptions"
          placeholder="请选择工序任务"
        />

        <div v-if="selectedOp" class="op-summary">
          <div><span class="muted">计划单号</span><strong class="mono">{{ selectedOp.planNo || ('#' + selectedOp.planId) }}</strong></div>
          <div><span class="muted">工序</span><strong>{{ selectedOp.opName }}</strong></div>
          <div><span class="muted">已报良品</span><strong class="num">{{ selectedOp.goodQty ?? 0 }}</strong></div>
          <div><span class="muted">状态</span><UiTag tone="blue">{{ selectedOp.status || 'IN_PROGRESS' }}</UiTag></div>
        </div>

        <div class="qty-grid">
          <UiInput v-model="reportForm.goodQty" label="良品数量" type="number" min="0" />
          <UiInput v-model="reportForm.scrapQty" label="报废数量" type="number" min="0" />
          <UiInput v-model="reportForm.reworkQty" label="返工数量" type="number" min="0" />
        </div>

        <div class="form-row-2">
          <UiInput v-model.trim="reportForm.downtimeReason" label="停机原因（选填）" placeholder="如 换模 / 缺料 / 设备故障" />
          <UiInput v-model="reportForm.downtimeMinutes" label="停机时长（分钟）" type="number" min="0" />
        </div>

        <UiInput v-model.trim="reportForm.note" label="备注" type="textarea" rows="2" />

        <label v-if="Number(reportForm.scrapQty) > 0" class="check-label ticket-check">
          <input v-model="reportForm.createQualityTicket" type="checkbox" />
          报废数量大于 0，同时自动创建品质异常单
        </label>

        <div class="action-row">
          <UiButton variant="primary" type="submit" :loading="submitting">提交报工</UiButton>
        </div>
      </form>
    </UiPanel>

    <div class="side-stack">
      <UiPanel title="快速停机登记">
        <form class="form-stack" @submit.prevent="submitDowntime">
          <p v-if="dtError" class="notice error">{{ dtError }}</p>
          <div class="form-row-2">
            <UiInput v-model.trim="dtForm.reason" label="停机原因 *" placeholder="如 刀具磨损" />
            <UiInput v-model="dtForm.minutes" label="停机时长(分) *" type="number" min="1" />
          </div>
          <UiInput v-model.trim="dtForm.note" label="说明" placeholder="选填" />
          <div class="action-row">
            <UiButton variant="secondary" size="sm" type="submit" :loading="dtPending">登记停机</UiButton>
          </div>
        </form>
      </UiPanel>

      <UiPanel title="本次会话报工记录" flush>
        <DataTable :columns="reportColumns" :rows="recentReports" compact :min-width="480" empty-title="暂无本次报工记录" />
      </UiPanel>
    </div>
  </div>

  <UiPanel title="近期停机日志" flush>
    <DataTable
      :columns="dtColumns"
      :rows="downtimeLoad.data.value"
      :loading="downtimeLoad.loading.value"
      :error="downtimeLoad.error.value"
      compact
      empty-title="暂无停机日志"
      @retry="downtimeLoad.load"
    />
  </UiPanel>
</template>

<style scoped>
.report-layout { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr); gap: 16px; margin-bottom: 16px; }
@media (max-width: 960px) { .report-layout { grid-template-columns: 1fr; } }
.side-stack { display: flex; flex-direction: column; gap: 16px; }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.form-row-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.qty-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; }
.op-summary {
  display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px;
  padding: 10px 12px; background: var(--bg); border: 1px solid var(--line); border-radius: var(--radius);
}
.op-summary > div { display: flex; flex-direction: column; gap: 2px; }
.ticket-check { padding: 8px 10px; border: 1px solid var(--warn-line); background: var(--warn-bg); border-radius: var(--radius-sm); }
</style>
