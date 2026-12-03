<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import {
  FilterBar, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiSelect, UiTag
} from '../shared/ui'

function isoDate(d) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

function defaultRange() {
  const start = new Date()
  const end = new Date()
  end.setDate(start.getDate() + 6)
  return { from: isoDate(start), to: isoDate(end) }
}

const range = reactive(defaultRange())
const notice = ref('')
const autoPending = ref(false)

const scheduleLoad = useLoad(null, () => request('/production/schedule', { query: { from: range.from, to: range.to } }))
const teamsLoad = useLoad([], async () => {
  const res = await request('/workforce/teams')
  return Array.isArray(res) ? res : (res?.items || [])
})
const employeesLoad = useLoad([], async () => {
  const res = await request('/workforce/employees', { query: { status: 'ACTIVE' } })
  return Array.isArray(res) ? res : (res?.items || [])
})

const dates = computed(() => {
  if (scheduleLoad.data.value?.dates?.length) return scheduleLoad.data.value.dates
  const list = []
  if (!range.from || !range.to) return list
  const cur = new Date(range.from)
  const end = new Date(range.to)
  for (let i = 0; i < 31 && cur <= end; i++) {
    list.push(isoDate(cur))
    cur.setDate(cur.getDate() + 1)
  }
  return list
})

const workCenters = computed(() => scheduleLoad.data.value?.workCenters || [])
const ops = computed(() => scheduleLoad.data.value?.ops || scheduleLoad.data.value?.operations || [])

function cellOps(wcId, date) {
  return ops.value.filter(op => String(op.workCenterId) === String(wcId) && (op.plannedDate === date || op.scheduledDate === date))
}

function cellLoadMinutes(wcId, date) {
  return cellOps(wcId, date).reduce((sum, op) => sum + Number(op.plannedMinutes ?? op.standardMinutes ?? 0), 0)
}

function isOverloaded(wc, date) {
  const cap = Number(wc.dailyCapacityMinutes || 480)
  return cellLoadMinutes(wc.id, date) > cap
}

async function runAutoSchedule() {
  autoPending.value = true
  notice.value = ''
  try {
    const res = await post('/production/schedule/auto', { from: range.from, to: range.to })
    notice.value = res?.message || `自动排产完成，已安排 ${res?.scheduledCount ?? 0} 道工序。`
    await scheduleLoad.load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    autoPending.value = false
  }
}

// Op edit / assign drawer
const drawerOpen = ref(false)
const activeOp = ref(null)
const savePending = ref(false)
const assignPending = ref(false)
const drawerError = ref('')
const assignError = ref('')

const schedForm = reactive({ plannedDate: '', workCenterId: '', plannedMinutes: 60 })
const assignForm = reactive({ teamId: '', employeeId: '' })

function openOp(op) {
  activeOp.value = op
  schedForm.plannedDate = op.plannedDate || op.scheduledDate || range.from
  schedForm.workCenterId = op.workCenterId ? String(op.workCenterId) : ''
  schedForm.plannedMinutes = op.plannedMinutes ?? op.standardMinutes ?? 60
  assignForm.teamId = op.teamId ? String(op.teamId) : ''
  assignForm.employeeId = op.employeeId ? String(op.employeeId) : ''
  drawerError.value = ''
  assignError.value = ''
  drawerOpen.value = true
}

async function saveSchedule() {
  if (!activeOp.value) return
  savePending.value = true
  drawerError.value = ''
  try {
    await put(`/production/ops/${activeOp.value.id}/schedule`, {
      plannedDate: schedForm.plannedDate,
      workCenterId: schedForm.workCenterId ? Number(schedForm.workCenterId) : null,
      plannedMinutes: Number(schedForm.plannedMinutes || 60)
    })
    notice.value = '工序排期已更新。'
    drawerOpen.value = false
    await scheduleLoad.load()
  } catch (e) {
    drawerError.value = errorMessage(e)
  } finally {
    savePending.value = false
  }
}

async function saveAssign() {
  if (!activeOp.value) return
  assignPending.value = true
  assignError.value = ''
  try {
    await post(`/production/ops/${activeOp.value.id}/assign`, {
      teamId: assignForm.teamId ? Number(assignForm.teamId) : null,
      employeeId: assignForm.employeeId ? Number(assignForm.employeeId) : null
    })
    notice.value = '班组/操作员指派已更新。'
    drawerOpen.value = false
    await scheduleLoad.load()
  } catch (e) {
    assignError.value = errorMessage(e)
  } finally {
    assignPending.value = false
  }
}

const wcOptions = computed(() => workCenters.value.map(w => ({ value: String(w.id), label: `${w.code} - ${w.name}` })))
const teamOptions = computed(() => teamsLoad.data.value.map(t => ({ value: String(t.id), label: t.name })))
const empOptions = computed(() => employeesLoad.data.value.map(e => ({ value: String(e.id), label: `${e.employeeNo || ''} ${e.name}`.trim() })))

onMounted(() => {
  scheduleLoad.load()
  teamsLoad.load()
  employeesLoad.load()
})
</script>

<template>
  <PageHeader title="生产排产" description="按工作中心与日期查看工序甘特排程，支持超负荷预警与一键贪心排产。">
    <UiButton variant="primary" :loading="autoPending" @click="runAutoSchedule">一键自动排产</UiButton>
  </PageHeader>

  <FilterBar show-submit submit-text="查询排程" @submit="scheduleLoad.load">
    <UiInput v-model="range.from" label="开始日期" type="date" />
    <UiInput v-model="range.to" label="结束日期" type="date" />
  </FilterBar>

  <p v-if="notice" class="notice">{{ notice }}</p>

  <LoadState :loading="scheduleLoad.loading.value" :error="scheduleLoad.error.value" @retry="scheduleLoad.load">
    <UiPanel flush>
      <div class="gantt-scroll">
        <table class="gantt-table">
          <thead>
            <tr>
              <th class="wc-col">工作中心 / 日产能</th>
              <th v-for="d in dates" :key="d" class="date-col num">{{ d }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="wc in workCenters" :key="wc.id">
              <td class="wc-cell">
                <strong>{{ wc.name }}</strong>
                <div class="muted num">{{ wc.code }} · {{ wc.dailyCapacityMinutes || 480 }}分/天</div>
              </td>
              <td
                v-for="d in dates"
                :key="d"
                class="gantt-cell"
                :class="{ overload: isOverloaded(wc, d) }"
              >
                <div class="cell-load num">
                  <span>{{ cellLoadMinutes(wc.id, d) }} / {{ wc.dailyCapacityMinutes || 480 }}分</span>
                  <UiTag v-if="isOverloaded(wc, d)" tone="red">超载</UiTag>
                </div>
                <div class="op-list">
                  <button
                    v-for="op in cellOps(wc.id, d)"
                    :key="op.id"
                    type="button"
                    class="op-card"
                    @click="openOp(op)"
                  >
                    <div class="op-title">{{ op.planNo || ('#' + op.planId) }} · {{ op.opName }}</div>
                    <div class="op-meta num">
                      <span>{{ op.plannedMinutes ?? op.standardMinutes ?? 0 }}分</span>
                      <span v-if="op.assigneeName || op.teamName">{{ op.assigneeName || op.teamName }}</span>
                    </div>
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </UiPanel>
  </LoadState>

  <UiDrawer
    v-if="drawerOpen && activeOp"
    :title="`排产调整 · ${activeOp.opName}`"
    :subtitle="`计划单号：${activeOp.planNo || ('#' + activeOp.planId)}`"
    @close="drawerOpen = false"
  >
    <div class="form-stack">
      <div class="section-box">
        <h3>排期设置</h3>
        <p v-if="drawerError" class="notice error">{{ drawerError }}</p>
        <UiSelect v-model="schedForm.workCenterId" label="工作中心" :options="wcOptions" placeholder="选择工作中心" />
        <UiInput v-model="schedForm.plannedDate" label="计划日期" type="date" />
        <UiInput v-model="schedForm.plannedMinutes" label="计划工时（分钟）" type="number" min="1" />
        <div class="action-row">
          <UiButton variant="primary" size="sm" :loading="savePending" @click="saveSchedule">保存排期</UiButton>
        </div>
      </div>

      <div class="section-box">
        <h3>班组与操作员指派</h3>
        <p v-if="activeOp.requiredSkillCode" class="muted">要求技能编码：<span class="mono">{{ activeOp.requiredSkillCode }}</span></p>
        <p v-if="assignError" class="notice error">{{ assignError }}</p>
        <UiSelect v-model="assignForm.teamId" label="指派班组" :options="teamOptions" placeholder="不指定班组" />
        <UiSelect v-model="assignForm.employeeId" label="指派操作员" :options="empOptions" placeholder="不指定操作员" />
        <div class="action-row">
          <UiButton variant="secondary" size="sm" :loading="assignPending" @click="saveAssign">确认指派</UiButton>
        </div>
      </div>
    </div>
  </UiDrawer>
</template>

<style scoped>
.gantt-scroll { overflow-x: auto; }
.gantt-table { width: 100%; border-collapse: collapse; min-width: 820px; }
.gantt-table th, .gantt-table td { border: 1px solid var(--line); padding: 8px; vertical-align: top; }
.gantt-table th { background: var(--bg); font-weight: 600; text-align: left; white-space: nowrap; }
.wc-col, .wc-cell { width: 180px; min-width: 180px; background: var(--surface); }
.date-col { min-width: 150px; }
.gantt-cell { background: var(--surface); }
.gantt-cell.overload { background: var(--danger-bg); }
.cell-load { display: flex; align-items: center; justify-content: space-between; font-size: 11px; color: var(--ink-500); margin-bottom: 6px; }
.op-list { display: flex; flex-direction: column; gap: 6px; }
.op-card {
  width: 100%; text-align: left; padding: 6px 8px; border: 1px solid var(--brand-line);
  border-radius: var(--radius-sm); background: var(--brand-soft); cursor: pointer;
}
.op-card:hover { border-color: var(--brand); }
.op-title { font-weight: 600; font-size: 12px; color: var(--ink-900); }
.op-meta { display: flex; justify-content: space-between; font-size: 11px; color: var(--ink-600); margin-top: 2px; }
.form-stack { display: flex; flex-direction: column; gap: 16px; }
.section-box { display: flex; flex-direction: column; gap: 10px; padding: 12px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--bg); }
.section-box h3 { font-size: 13px; font-weight: 600; }
</style>
