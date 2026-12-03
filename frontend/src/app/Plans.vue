<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { errorMessage, formatDate, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import {
  DataTable, FilterBar, PageHeader, UiButton, UiDrawer,
  UiInput, UiPanel, UiSelect, UiTabs, UiTag
} from '../shared/ui'

const router = useRouter()
const activeTab = ref('plans')
const mainTabs = [
  { value: 'plans', label: '生产计划' },
  { value: 'workcenters', label: '工作中心' },
  { value: 'routings', label: '工艺路线' }
]

const statusMap = {
  DRAFT: { label: '草稿', tone: 'neutral' },
  RELEASED: { label: '已下达', tone: 'blue' },
  IN_PROGRESS: { label: '生产中', tone: 'amber' },
  COMPLETED: { label: '已完工', tone: 'green' },
  CLOSED: { label: '已关闭', tone: 'neutral' },
  CANCELLED: { label: '已取消', tone: 'red' }
}
const statusOptions = Object.entries(statusMap).map(([value, item]) => ({ value, label: item.label }))

const opStatusMap = {
  PENDING: { label: '待排产', tone: 'neutral' },
  SCHEDULED: { label: '已排产', tone: 'blue' },
  IN_PROGRESS: { label: '加工中', tone: 'amber' },
  COMPLETED: { label: '已完工', tone: 'green' }
}

const filters = reactive({ status: '', search: '' })
const plansLoad = useLoad([], async () => {
  const res = await request('/production/plans', { query: filters })
  return Array.isArray(res) ? res : (res?.items || [])
})
const wcLoad = useLoad([], async () => {
  const res = await request('/production/work-centers')
  return Array.isArray(res) ? res : (res?.items || [])
})
const routingLoad = useLoad([], async () => {
  const res = await request('/production/routings')
  return Array.isArray(res) ? res : (res?.items || [])
})

const notice = ref('')
const planColumns = [
  { key: 'planNo', label: '计划单号', width: 150, nowrap: true, sortable: true },
  { key: 'productCode', label: '产品编码', width: 130, nowrap: true },
  { key: 'productName', label: '产品名称', minWidth: 160 },
  { key: 'targetQty', label: '计划数量', width: 100, align: 'right', sortable: true },
  { key: 'completedQty', label: '完工数量', width: 100, align: 'right' },
  { key: 'dueDate', label: '交期', width: 112, nowrap: true, sortable: true, format: v => formatDate(v) },
  { key: 'status', label: '状态', width: 96, nowrap: true },
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
]

const wcColumns = [
  { key: 'code', label: '编码', width: 120, nowrap: true },
  { key: 'name', label: '名称', minWidth: 160 },
  { key: 'workshop', label: '车间', width: 120 },
  { key: 'dailyCapacityMinutes', label: '日产能(分钟)', width: 120, align: 'right' },
  { key: 'active', label: '状态', width: 90, nowrap: true },
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
]

const routingColumns = [
  { key: 'code', label: '路线编码', width: 130, nowrap: true },
  { key: 'productCode', label: '产品编码', width: 130, nowrap: true },
  { key: 'name', label: '路线名称', minWidth: 160 },
  { key: 'stepsCount', label: '工序数', width: 90, align: 'right' },
  { key: 'version', label: '版本', width: 80, nowrap: true }
]

const opColumns = [
  { key: 'seq', label: '序号', width: 64, align: 'right' },
  { key: 'opName', label: '工序名称', minWidth: 120 },
  { key: 'workCenterName', label: '工作中心', width: 120 },
  { key: 'plannedDate', label: '计划日期', width: 110, format: v => formatDate(v) },
  { key: 'goodQty', label: '良品', width: 76, align: 'right' },
  { key: 'scrapQty', label: '报废', width: 76, align: 'right' },
  { key: 'status', label: '状态', width: 90, nowrap: true }
]

// Create manual plan drawer
const createOpen = ref(false)
const createPending = ref(false)
const createError = ref('')
const createForm = reactive({
  planNo: '', productCode: '', productName: '', targetQty: 100, dueDate: '', routingId: '', priority: 1, note: ''
})

function openCreate() {
  Object.assign(createForm, { planNo: '', productCode: '', productName: '', targetQty: 100, dueDate: '', routingId: '', priority: 1, note: '' })
  createError.value = ''
  createOpen.value = true
}

async function submitCreate() {
  if (!createForm.productCode.trim() || !createForm.targetQty) {
    createError.value = '请填写产品编码和计划数量。'
    return
  }
  createPending.value = true
  createError.value = ''
  try {
    await post('/production/plans', {
      ...createForm,
      targetQty: Number(createForm.targetQty),
      priority: Number(createForm.priority || 1),
      routingId: createForm.routingId ? Number(createForm.routingId) : null
    })
    createOpen.value = false
    notice.value = '生产计划已创建。'
    await plansLoad.load()
  } catch (e) {
    createError.value = errorMessage(e)
  } finally {
    createPending.value = false
  }
}

// Create from imported order reference drawer
const refOpen = ref(false)
const refPending = ref(false)
const refError = ref('')
const refForm = reactive({ referenceType: 'ORDER', referenceNo: '', dueDate: '', routingId: '', note: '' })

function openFromRef() {
  Object.assign(refForm, { referenceType: 'ORDER', referenceNo: '', dueDate: '', routingId: '', note: '' })
  refError.value = ''
  refOpen.value = true
}

async function submitFromRef() {
  if (!refForm.referenceNo.trim()) {
    refError.value = '请填写导入订单号或引用编号。'
    return
  }
  refPending.value = true
  refError.value = ''
  try {
    await post('/production/plans/from-reference', {
      ...refForm,
      routingId: refForm.routingId ? Number(refForm.routingId) : null
    })
    refOpen.value = false
    notice.value = '已从订单引用生成生产计划。'
    await plansLoad.load()
  } catch (e) {
    refError.value = errorMessage(e)
  } finally {
    refPending.value = false
  }
}

// Plan detail drawer
const detailOpen = ref(false)
const selectedPlan = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const transitionPending = ref(false)

async function openDetail(row) {
  selectedPlan.value = row
  detailOpen.value = true
  detailError.value = ''
  detailLoading.value = true
  try {
    const full = await request('/production/plans/' + row.id)
    if (full) selectedPlan.value = full
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    detailLoading.value = false
  }
}

const nextTransitions = computed(() => {
  const s = selectedPlan.value?.status
  if (s === 'DRAFT') return [{ to: 'RELEASED', label: '下达计划', variant: 'primary' }, { to: 'CANCELLED', label: '取消计划', variant: 'danger' }]
  if (s === 'RELEASED') return [{ to: 'IN_PROGRESS', label: '开始生产', variant: 'primary' }, { to: 'CANCELLED', label: '取消计划', variant: 'danger' }]
  if (s === 'IN_PROGRESS') return [{ to: 'COMPLETED', label: '标记完工', variant: 'primary' }]
  if (s === 'COMPLETED') return [{ to: 'CLOSED', label: '关闭计划', variant: 'secondary' }]
  return []
})

function analyzePlanWithAi() {
  if (!selectedPlan.value) return
  const planNo = selectedPlan.value.planNo || ('#' + selectedPlan.value.id)
  router.push({
    path: '/app/assistant',
    query: {
      prompt: `请对生产计划 ${planNo} 做交期与产能分析`,
      context: `plan:${selectedPlan.value.id}`
    }
  })
}

async function transitionStatus(targetStatus) {
  if (!selectedPlan.value) return
  transitionPending.value = true
  detailError.value = ''
  try {
    const updated = await post(`/production/plans/${selectedPlan.value.id}/status`, { status: targetStatus })
    selectedPlan.value = updated || { ...selectedPlan.value, status: targetStatus }
    notice.value = `计划状态已更新为「${statusMap[targetStatus]?.label || targetStatus}」。`
    await plansLoad.load()
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    transitionPending.value = false
  }
}

// Work center create/edit drawer
const wcOpen = ref(false)
const wcPending = ref(false)
const wcError = ref('')
const wcEditing = ref(null)
const wcForm = reactive({ code: '', name: '', workshop: '', dailyCapacityMinutes: 480, active: true })

function openWc(item = null) {
  wcEditing.value = item
  Object.assign(wcForm, {
    code: item?.code || '',
    name: item?.name || '',
    workshop: item?.workshop || '',
    dailyCapacityMinutes: item?.dailyCapacityMinutes ?? 480,
    active: item?.active ?? true
  })
  wcError.value = ''
  wcOpen.value = true
}

async function saveWc() {
  if (!wcForm.code.trim() || !wcForm.name.trim()) {
    wcError.value = '请填写工作中心编码与名称。'
    return
  }
  wcPending.value = true
  wcError.value = ''
  try {
    const payload = { ...wcForm, dailyCapacityMinutes: Number(wcForm.dailyCapacityMinutes || 480) }
    if (wcEditing.value?.id) await put('/production/work-centers/' + wcEditing.value.id, payload)
    else await post('/production/work-centers', payload)
    wcOpen.value = false
    notice.value = wcEditing.value ? '工作中心已更新。' : '工作中心已新增。'
    await wcLoad.load()
  } catch (e) {
    wcError.value = errorMessage(e)
  } finally {
    wcPending.value = false
  }
}

// Routing create drawer
const rtOpen = ref(false)
const rtPending = ref(false)
const rtError = ref('')
const rtForm = reactive({ code: '', productCode: '', name: '', version: 'V1', steps: [] })

function openRt() {
  Object.assign(rtForm, {
    code: '', productCode: '', name: '', version: 'V1',
    steps: [{ seq: 10, opName: '', workCenterId: '', standardMinutes: 30, requiredSkillCode: '' }]
  })
  rtError.value = ''
  rtOpen.value = true
}

function addRtStep() {
  const nextSeq = (rtForm.steps.length + 1) * 10
  rtForm.steps.push({ seq: nextSeq, opName: '', workCenterId: '', standardMinutes: 30, requiredSkillCode: '' })
}

function removeRtStep(idx) {
  rtForm.steps.splice(idx, 1)
}

async function saveRt() {
  if (!rtForm.code.trim() || !rtForm.productCode.trim() || !rtForm.name.trim()) {
    rtError.value = '请填写路线编码、产品编码与名称。'
    return
  }
  rtPending.value = true
  rtError.value = ''
  try {
    await post('/production/routings', {
      ...rtForm,
      steps: rtForm.steps.filter(s => s.opName.trim()).map(s => ({
        seq: Number(s.seq),
        opName: s.opName.trim(),
        workCenterId: s.workCenterId ? Number(s.workCenterId) : null,
        standardMinutes: Number(s.standardMinutes || 30),
        requiredSkillCode: s.requiredSkillCode.trim() || null
      }))
    })
    rtOpen.value = false
    notice.value = '工艺路线已创建。'
    await routingLoad.load()
  } catch (e) {
    rtError.value = errorMessage(e)
  } finally {
    rtPending.value = false
  }
}

const routingOptions = computed(() => routingLoad.data.value.map(r => ({ value: String(r.id), label: `${r.code} - ${r.name}` })))
const wcOptions = computed(() => wcLoad.data.value.map(w => ({ value: String(w.id), label: `${w.code} - ${w.name}` })))

function resetFilters() {
  filters.status = ''
  filters.search = ''
  plansLoad.load()
}

onMounted(() => {
  plansLoad.load()
  wcLoad.load()
  routingLoad.load()
})
</script>

<template>
  <PageHeader title="生产计划" description="管理生产计划创建、订单转计划、状态流转以及工作中心与工艺路线。">
    <template v-if="activeTab === 'plans'">
      <UiButton variant="secondary" @click="openFromRef">从订单引用创建</UiButton>
      <UiButton variant="primary" icon="plus" @click="openCreate">新建计划</UiButton>
    </template>
    <UiButton v-else-if="activeTab === 'workcenters'" variant="primary" icon="plus" @click="openWc()">新增工作中心</UiButton>
    <UiButton v-else variant="primary" icon="plus" @click="openRt">新增工艺路线</UiButton>
  </PageHeader>

  <UiTabs v-model="activeTab" :tabs="mainTabs" />
  <p v-if="notice" class="notice">{{ notice }}</p>

  <template v-if="activeTab === 'plans'">
    <FilterBar show-submit show-reset @submit="plansLoad.load" @reset="resetFilters">
      <UiSelect v-model="filters.status" label="状态" :options="statusOptions" placeholder="全部状态" />
      <UiInput v-model.trim="filters.search" class="filter-grow" label="关键词" icon="search" placeholder="搜索计划单号、产品编码或名称" />
    </FilterBar>

    <UiPanel flush>
      <DataTable
        :columns="planColumns"
        :rows="plansLoad.data.value"
        :loading="plansLoad.loading.value"
        :error="plansLoad.error.value"
        clickable
        empty-title="暂无生产计划"
        empty-description="点击右上角「新建计划」或「从订单引用创建」。"
        @row-click="openDetail"
        @retry="plansLoad.load"
      >
        <template #cell-planNo="{ value }">
          <span class="mono">{{ value || '—' }}</span>
        </template>
        <template #cell-status="{ value }">
          <UiTag :tone="statusMap[value]?.tone || 'neutral'" dot>{{ statusMap[value]?.label || value || '—' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click.stop="openDetail(row)">详情</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </template>

  <template v-else-if="activeTab === 'workcenters'">
    <UiPanel flush>
      <DataTable
        :columns="wcColumns"
        :rows="wcLoad.data.value"
        :loading="wcLoad.loading.value"
        :error="wcLoad.error.value"
        empty-title="暂无工作中心"
        @retry="wcLoad.load"
      >
        <template #cell-code="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-active="{ value }">
          <UiTag :tone="value ? 'green' : 'neutral'" dot>{{ value ? '启用' : '停用' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click="openWc(row)">编辑</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </template>

  <template v-else>
    <UiPanel flush>
      <DataTable
        :columns="routingColumns"
        :rows="routingLoad.data.value"
        :loading="routingLoad.loading.value"
        :error="routingLoad.error.value"
        empty-title="暂无工艺路线"
        @retry="routingLoad.load"
      >
        <template #cell-code="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-stepsCount="{ row }">{{ row.steps?.length ?? row.stepsCount ?? 0 }}</template>
      </DataTable>
    </UiPanel>
  </template>

  <!-- Manual Create Plan Drawer -->
  <UiDrawer v-if="createOpen" title="新建生产计划" subtitle="手工录入生产计划并关联工艺路线" @close="createOpen = false">
    <form id="create-plan-form" class="form-stack" @submit.prevent="submitCreate">
      <p v-if="createError" class="notice error">{{ createError }}</p>
      <UiInput v-model.trim="createForm.planNo" label="计划单号（选填，留空自动生成）" placeholder="如 PLAN-20261126-01" />
      <div class="form-row-2">
        <UiInput v-model.trim="createForm.productCode" label="产品编码 *" required placeholder="如 P-1001" />
        <UiInput v-model.trim="createForm.productName" label="产品名称" placeholder="产品名称" />
      </div>
      <div class="form-row-2">
        <UiInput v-model="createForm.targetQty" label="计划数量 *" type="number" min="1" required />
        <UiInput v-model="createForm.dueDate" label="计划交期" type="date" />
      </div>
      <div class="form-row-2">
        <UiSelect v-model="createForm.routingId" label="工艺路线" :options="routingOptions" placeholder="默认路线" />
        <UiInput v-model="createForm.priority" label="优先级 (1-5)" type="number" min="1" max="5" />
      </div>
      <UiInput v-model.trim="createForm.note" label="备注" type="textarea" rows="3" />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="createOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="create-plan-form" :loading="createPending">创建计划</UiButton>
    </template>
  </UiDrawer>

  <!-- Create From Reference Drawer -->
  <UiDrawer v-if="refOpen" title="从订单引用创建计划" subtitle="基于已导入的订单或工单引用自动生成生产计划" @close="refOpen = false">
    <form id="ref-plan-form" class="form-stack" @submit.prevent="submitFromRef">
      <p v-if="refError" class="notice error">{{ refError }}</p>
      <UiSelect
        v-model="refForm.referenceType"
        label="引用类型"
        :options="[{ value: 'ORDER', label: '销售订单 (ORDER)' }, { value: 'WORK_ORDER', label: '生产工单 (WORK_ORDER)' }]"
      />
      <UiInput v-model.trim="refForm.referenceNo" label="引用单号 *" required placeholder="输入已导入的订单编号" />
      <UiInput v-model="refForm.dueDate" label="期望交期" type="date" />
      <UiSelect v-model="refForm.routingId" label="工艺路线" :options="routingOptions" placeholder="自动匹配" />
      <UiInput v-model.trim="refForm.note" label="备注" type="textarea" rows="2" />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="refOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="ref-plan-form" :loading="refPending">生成计划</UiButton>
    </template>
  </UiDrawer>

  <!-- Plan Detail Drawer -->
  <UiDrawer
    v-if="detailOpen && selectedPlan"
    wide
    :title="selectedPlan.planNo || ('计划 #' + selectedPlan.id)"
    :subtitle="`${selectedPlan.productCode || ''} ${selectedPlan.productName || ''}`.trim()"
    @close="detailOpen = false"
  >
    <template #actions>
      <UiTag :tone="statusMap[selectedPlan.status]?.tone || 'neutral'" dot>
        {{ statusMap[selectedPlan.status]?.label || selectedPlan.status }}
      </UiTag>
    </template>

    <div class="form-stack">
      <p v-if="detailError" class="notice error">{{ detailError }}</p>
      <div class="detail-meta">
        <div><span class="muted">计划数量</span><strong class="num">{{ selectedPlan.targetQty ?? '—' }}</strong></div>
        <div><span class="muted">完工数量</span><strong class="num">{{ selectedPlan.completedQty ?? 0 }}</strong></div>
        <div><span class="muted">交期</span><strong class="num">{{ formatDate(selectedPlan.dueDate) }}</strong></div>
        <div><span class="muted">优先级</span><strong class="num">{{ selectedPlan.priority ?? 1 }}</strong></div>
      </div>

      <div class="action-row">
        <UiButton
          v-for="tr in nextTransitions"
          :key="tr.to"
          :variant="tr.variant"
          size="sm"
          :loading="transitionPending"
          @click="transitionStatus(tr.to)"
        >{{ tr.label }}</UiButton>
        <UiButton variant="secondary" size="sm" icon="sparkles" @click="analyzePlanWithAi">AI 交期与产能分析</UiButton>
      </div>

      <div>
        <h3 class="section-sub">工序明细</h3>
        <DataTable
          :columns="opColumns"
          :rows="selectedPlan.ops || selectedPlan.operations || []"
          :loading="detailLoading"
          compact
          :min-width="520"
          empty-title="暂无工序明细"
        >
          <template #cell-status="{ value }">
            <UiTag :tone="opStatusMap[value]?.tone || 'neutral'">{{ opStatusMap[value]?.label || value || '—' }}</UiTag>
          </template>
        </DataTable>
      </div>
    </div>
  </UiDrawer>

  <!-- Work Center Drawer -->
  <UiDrawer v-if="wcOpen" :title="wcEditing ? '编辑工作中心' : '新增工作中心'" @close="wcOpen = false">
    <form id="wc-form" class="form-stack" @submit.prevent="saveWc">
      <p v-if="wcError" class="notice error">{{ wcError }}</p>
      <UiInput v-model.trim="wcForm.code" label="工作中心编码 *" required placeholder="如 WC-CNC-01" />
      <UiInput v-model.trim="wcForm.name" label="工作中心名称 *" required placeholder="如 数控加工一线" />
      <UiInput v-model.trim="wcForm.workshop" label="所属车间" placeholder="如 一车间" />
      <UiInput v-model="wcForm.dailyCapacityMinutes" label="日产能（分钟）" type="number" min="60" step="30" />
      <label class="check-label"><input v-model="wcForm.active" type="checkbox" /> 启用该工作中心</label>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="wcOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="wc-form" :loading="wcPending">保存</UiButton>
    </template>
  </UiDrawer>

  <!-- Routing Drawer -->
  <UiDrawer v-if="rtOpen" wide title="新增工艺路线" @close="rtOpen = false">
    <form id="rt-form" class="form-stack" @submit.prevent="saveRt">
      <p v-if="rtError" class="notice error">{{ rtError }}</p>
      <div class="form-row-2">
        <UiInput v-model.trim="rtForm.code" label="路线编码 *" required placeholder="如 RT-1001" />
        <UiInput v-model.trim="rtForm.productCode" label="产品编码 *" required placeholder="如 P-1001" />
      </div>
      <div class="form-row-2">
        <UiInput v-model.trim="rtForm.name" label="路线名称 *" required placeholder="如 壳体标准工艺" />
        <UiInput v-model.trim="rtForm.version" label="版本" placeholder="V1" />
      </div>
      <div class="step-head">
        <h3 class="section-sub">工序步骤</h3>
        <UiButton variant="secondary" size="sm" @click="addRtStep">添加工序</UiButton>
      </div>
      <div v-for="(step, idx) in rtForm.steps" :key="idx" class="step-row">
        <UiInput v-model="step.seq" label="序号" type="number" style="width:72px" />
        <UiInput v-model.trim="step.opName" label="工序名" placeholder="如 粗车" />
        <UiSelect v-model="step.workCenterId" label="工作中心" :options="wcOptions" placeholder="选择" />
        <UiInput v-model="step.standardMinutes" label="工时(分)" type="number" style="width:84px" />
        <UiInput v-model.trim="step.requiredSkillCode" label="技能编码" placeholder="选填" style="width:100px" />
        <UiButton variant="ghost" size="sm" @click="removeRtStep(idx)">删</UiButton>
      </div>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="rtOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="rt-form" :loading="rtPending">保存路线</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.form-row-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.detail-meta { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; padding: 12px; background: var(--bg); border: 1px solid var(--line); border-radius: var(--radius); }
.detail-meta > div { display: flex; flex-direction: column; gap: 2px; }
.section-sub { font-size: 13px; font-weight: 600; color: var(--ink-900); margin-bottom: 8px; }
.step-head { display: flex; align-items: center; justify-content: space-between; margin-top: 4px; }
.step-row { display: flex; align-items: flex-end; gap: 8px; padding: 8px; border: 1px solid var(--line); border-radius: var(--radius-sm); background: var(--bg); }
</style>
