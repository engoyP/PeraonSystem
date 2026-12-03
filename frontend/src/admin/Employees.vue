<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, formatDate, post, put, request, upload } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import {
  DataTable, FilterBar, PageHeader, UiButton, UiDrawer,
  UiInput, UiPanel, UiSelect, UiTabs, UiTag
} from '../shared/ui'

const activeTab = ref('employees')
const mainTabs = [
  { value: 'employees', label: '员工档案' },
  { value: 'positions', label: '岗位管理' }
]

const statusMap = {
  ACTIVE: { label: '在职', tone: 'green' },
  PROBATION: { label: '试用期', tone: 'blue' },
  ON_LEAVE: { label: '休假', tone: 'amber' },
  RESIGNED: { label: '已离职', tone: 'neutral' }
}
const statusOptions = Object.entries(statusMap).map(([value, item]) => ({ value, label: item.label }))

const filters = reactive({ departmentId: '', status: '', search: '' })
const notice = ref('')
const importInput = ref(null)

const empLoad = useLoad([], async () => {
  const res = await request('/workforce/employees', { query: filters })
  return Array.isArray(res) ? res : (res?.items || [])
})
const deptLoad = useLoad([], async () => {
  const res = await request('/admin/departments')
  return Array.isArray(res) ? res : (res?.items || [])
})
const posLoad = useLoad([], async () => {
  const res = await request('/workforce/positions')
  return Array.isArray(res) ? res : (res?.items || [])
})
const rolesLoad = useLoad([], async () => {
  const res = await request('/admin/roles')
  return Array.isArray(res) ? res : (res?.items || [])
})

const deptOptions = computed(() => deptLoad.data.value.map(d => ({ value: String(d.id), label: d.name })))
const posOptions = computed(() => posLoad.data.value.map(p => ({ value: String(p.id), label: p.name })))
const roleOptions = computed(() => rolesLoad.data.value.map(r => ({ value: String(r.id), label: r.name })))

const empColumns = [
  { key: 'employeeNo', label: '工号', width: 110, nowrap: true, sortable: true },
  { key: 'name', label: '姓名', width: 110, sortable: true },
  { key: 'departmentName', label: '部门', width: 130 },
  { key: 'positionName', label: '岗位', width: 130 },
  { key: 'phone', label: '手机号', width: 130, nowrap: true },
  { key: 'hireDate', label: '入职日期', width: 112, format: v => formatDate(v) },
  { key: 'status', label: '状态', width: 90, nowrap: true },
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
]

const posColumns = [
  { key: 'code', label: '岗位编码', width: 130, nowrap: true },
  { key: 'name', label: '岗位名称', minWidth: 160 },
  { key: 'level', label: '职级', width: 100 },
  { key: 'active', label: '状态', width: 90, nowrap: true },
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
]

const changeColumns = [
  { key: 'changeType', label: '类型', width: 100 },
  { key: 'effectiveDate', label: '生效日期', width: 110, format: v => formatDate(v) },
  { key: 'summary', label: '变动内容', minWidth: 180 },
  { key: 'reason', label: '原因', minWidth: 140 }
]

// Onboard drawer
const onboardOpen = ref(false)
const onboardPending = ref(false)
const onboardError = ref('')
const onboardForm = reactive({
  employeeNo: '', name: '', departmentId: '', positionId: '', phone: '', email: '', hireDate: ''
})

function openOnboard() {
  Object.assign(onboardForm, { employeeNo: '', name: '', departmentId: '', positionId: '', phone: '', email: '', hireDate: '' })
  onboardError.value = ''
  onboardOpen.value = true
}

async function submitOnboard() {
  if (!onboardForm.employeeNo.trim() || !onboardForm.name.trim()) {
    onboardError.value = '请填写工号与姓名。'
    return
  }
  onboardPending.value = true
  onboardError.value = ''
  try {
    await post('/workforce/employees', {
      ...onboardForm,
      departmentId: onboardForm.departmentId ? Number(onboardForm.departmentId) : null,
      positionId: onboardForm.positionId ? Number(onboardForm.positionId) : null
    })
    onboardOpen.value = false
    notice.value = '员工入职档案已创建。'
    await empLoad.load()
  } catch (e) {
    onboardError.value = errorMessage(e)
  } finally {
    onboardPending.value = false
  }
}

// CSV Import
const importPending = ref(false)
function triggerImport() {
  importInput.value?.click()
}
async function handleImportFile(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  importPending.value = true
  notice.value = ''
  try {
    const res = await upload('/workforce/employees/import', file)
    notice.value = res?.message || `CSV 导入完成，共导入 ${res?.importedCount ?? 0} 条记录。`
    await empLoad.load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    importPending.value = false
  }
}

// Detail drawer with 4 tabs
const detailOpen = ref(false)
const detailTab = ref('basic')
const detailTabs = [
  { value: 'basic', label: '基本信息' },
  { value: 'transfer', label: '调岗/离职' },
  { value: 'changes', label: '变动记录' },
  { value: 'account', label: '开通账号' }
]
const selectedEmp = ref(null)
const detailError = ref('')
const detailPending = ref(false)

const editForm = reactive({ name: '', departmentId: '', positionId: '', phone: '', email: '', status: 'ACTIVE' })
const transferForm = reactive({ departmentId: '', positionId: '', effectiveDate: '', reason: '' })
const resignForm = reactive({ effectiveDate: '', reason: '' })
const accountForm = reactive({ username: '', password: '', roleId: '' })

async function openDetail(row) {
  selectedEmp.value = row
  detailTab.value = 'basic'
  detailError.value = ''
  detailOpen.value = true
  try {
    const full = await request('/workforce/employees/' + row.id)
    if (full) selectedEmp.value = full
  } catch (e) {
    detailError.value = errorMessage(e)
  }
  const e = selectedEmp.value
  Object.assign(editForm, {
    name: e.name || '',
    departmentId: e.departmentId ? String(e.departmentId) : '',
    positionId: e.positionId ? String(e.positionId) : '',
    phone: e.phone || '',
    email: e.email || '',
    status: e.status || 'ACTIVE'
  })
  Object.assign(transferForm, {
    departmentId: e.departmentId ? String(e.departmentId) : '',
    positionId: e.positionId ? String(e.positionId) : '',
    effectiveDate: '',
    reason: ''
  })
  Object.assign(resignForm, { effectiveDate: '', reason: '' })
  Object.assign(accountForm, { username: e.employeeNo || '', password: '', roleId: '' })
}

async function saveBasic() {
  if (!selectedEmp.value) return
  detailPending.value = true
  detailError.value = ''
  try {
    const updated = await put('/workforce/employees/' + selectedEmp.value.id, {
      ...editForm,
      departmentId: editForm.departmentId ? Number(editForm.departmentId) : null,
      positionId: editForm.positionId ? Number(editForm.positionId) : null
    })
    if (updated) selectedEmp.value = updated
    notice.value = '员工基本信息已更新。'
    await empLoad.load()
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    detailPending.value = false
  }
}

async function submitTransfer() {
  if (!selectedEmp.value) return
  detailPending.value = true
  detailError.value = ''
  try {
    const updated = await post(`/workforce/employees/${selectedEmp.value.id}/transfer`, {
      departmentId: transferForm.departmentId ? Number(transferForm.departmentId) : null,
      positionId: transferForm.positionId ? Number(transferForm.positionId) : null,
      effectiveDate: transferForm.effectiveDate || null,
      reason: transferForm.reason.trim() || null
    })
    if (updated) selectedEmp.value = updated
    notice.value = '调岗记录已提交。'
    await empLoad.load()
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    detailPending.value = false
  }
}

async function submitResign() {
  if (!selectedEmp.value) return
  detailPending.value = true
  detailError.value = ''
  try {
    const updated = await post(`/workforce/employees/${selectedEmp.value.id}/resign`, {
      effectiveDate: resignForm.effectiveDate || null,
      reason: resignForm.reason.trim() || null
    })
    if (updated) selectedEmp.value = updated
    notice.value = '员工已办理离职。'
    await empLoad.load()
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    detailPending.value = false
  }
}

async function submitAccount() {
  if (!selectedEmp.value || !accountForm.username.trim()) {
    detailError.value = '请填写登录用户名。'
    return
  }
  detailPending.value = true
  detailError.value = ''
  try {
    await post(`/workforce/employees/${selectedEmp.value.id}/account`, {
      username: accountForm.username.trim(),
      password: accountForm.password || undefined,
      roleIds: accountForm.roleId ? [Number(accountForm.roleId)] : []
    })
    notice.value = '系统账号已开通并关联至该员工。'
    await openDetail(selectedEmp.value)
  } catch (e) {
    detailError.value = errorMessage(e)
  } finally {
    detailPending.value = false
  }
}

// Positions CRUD drawer
const posOpen = ref(false)
const posPending = ref(false)
const posError = ref('')
const posEditing = ref(null)
const posForm = reactive({ code: '', name: '', level: '', active: true })

function openPos(item = null) {
  posEditing.value = item
  Object.assign(posForm, {
    code: item?.code || '',
    name: item?.name || '',
    level: item?.level || '',
    active: item?.active ?? true
  })
  posError.value = ''
  posOpen.value = true
}

async function savePos() {
  if (!posForm.code.trim() || !posForm.name.trim()) {
    posError.value = '请填写岗位编码与名称。'
    return
  }
  posPending.value = true
  posError.value = ''
  try {
    if (posEditing.value?.id) await put('/workforce/positions/' + posEditing.value.id, posForm)
    else await post('/workforce/positions', posForm)
    posOpen.value = false
    notice.value = posEditing.value ? '岗位已更新。' : '岗位已新增。'
    await posLoad.load()
  } catch (e) {
    posError.value = errorMessage(e)
  } finally {
    posPending.value = false
  }
}

function resetFilters() {
  Object.assign(filters, { departmentId: '', status: '', search: '' })
  empLoad.load()
}

onMounted(() => {
  empLoad.load()
  deptLoad.load()
  posLoad.load()
  rolesLoad.load()
})
</script>

<template>
  <PageHeader title="人员管理" description="维护员工入离调转档案、岗位体系、CSV 批量导入导出及系统账号关联。">
    <template v-if="activeTab === 'employees'">
      <input ref="importInput" type="file" accept=".csv,text/csv" class="sr-only" @change="handleImportFile" />
      <UiButton variant="secondary" :loading="importPending" @click="triggerImport">导入 CSV</UiButton>
      <UiButton variant="secondary" href="/api/workforce/employees/export.csv">导出 CSV</UiButton>
      <UiButton variant="primary" icon="plus" @click="openOnboard">员工入职</UiButton>
    </template>
    <UiButton v-else variant="primary" icon="plus" @click="openPos()">新增岗位</UiButton>
  </PageHeader>

  <UiTabs v-model="activeTab" :tabs="mainTabs" />
  <p v-if="notice" class="notice">{{ notice }}</p>

  <template v-if="activeTab === 'employees'">
    <FilterBar show-submit show-reset @submit="empLoad.load" @reset="resetFilters">
      <UiSelect v-model="filters.departmentId" label="部门" :options="deptOptions" placeholder="全部部门" />
      <UiSelect v-model="filters.status" label="状态" :options="statusOptions" placeholder="全部状态" />
      <UiInput v-model.trim="filters.search" class="filter-grow" label="搜索" icon="search" placeholder="搜索工号、姓名或手机号" />
    </FilterBar>

    <UiPanel flush>
      <DataTable
        :columns="empColumns"
        :rows="empLoad.data.value"
        :loading="empLoad.loading.value"
        :error="empLoad.error.value"
        clickable
        empty-title="暂无员工记录"
        @row-click="openDetail"
        @retry="empLoad.load"
      >
        <template #cell-employeeNo="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-status="{ value }">
          <UiTag :tone="statusMap[value]?.tone || 'neutral'" dot>{{ statusMap[value]?.label || value || '—' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click.stop="openDetail(row)">管理</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </template>

  <template v-else>
    <UiPanel flush>
      <DataTable
        :columns="posColumns"
        :rows="posLoad.data.value"
        :loading="posLoad.loading.value"
        :error="posLoad.error.value"
        empty-title="暂无岗位记录"
        @retry="posLoad.load"
      >
        <template #cell-code="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-active="{ value }">
          <UiTag :tone="value ? 'green' : 'neutral'" dot>{{ value ? '启用' : '停用' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click="openPos(row)">编辑</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </template>

  <!-- Onboard Drawer -->
  <UiDrawer v-if="onboardOpen" title="员工入职" @close="onboardOpen = false">
    <form id="onboard-form" class="form-stack" @submit.prevent="submitOnboard">
      <p v-if="onboardError" class="notice error">{{ onboardError }}</p>
      <div class="form-row-2">
        <UiInput v-model.trim="onboardForm.employeeNo" label="工号 *" required placeholder="如 EMP-001" />
        <UiInput v-model.trim="onboardForm.name" label="姓名 *" required />
      </div>
      <div class="form-row-2">
        <UiSelect v-model="onboardForm.departmentId" label="部门" :options="deptOptions" placeholder="选择部门" />
        <UiSelect v-model="onboardForm.positionId" label="岗位" :options="posOptions" placeholder="选择岗位" />
      </div>
      <div class="form-row-2">
        <UiInput v-model.trim="onboardForm.phone" label="手机号" />
        <UiInput v-model="onboardForm.hireDate" label="入职日期" type="date" />
      </div>
      <UiInput v-model.trim="onboardForm.email" label="邮箱" type="email" />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="onboardOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="onboard-form" :loading="onboardPending">确认入职</UiButton>
    </template>
  </UiDrawer>

  <!-- Employee Detail Drawer -->
  <UiDrawer
    v-if="detailOpen && selectedEmp"
    wide
    :title="`${selectedEmp.name} (${selectedEmp.employeeNo})`"
    :subtitle="`${selectedEmp.departmentName || '未分配部门'} · ${selectedEmp.positionName || '未分配岗位'}`"
    @close="detailOpen = false"
  >
    <div class="form-stack">
      <UiTabs v-model="detailTab" :tabs="detailTabs" />
      <p v-if="detailError" class="notice error">{{ detailError }}</p>

      <form v-if="detailTab === 'basic'" class="form-stack" @submit.prevent="saveBasic">
        <div class="form-row-2">
          <UiInput v-model.trim="editForm.name" label="姓名 *" required />
          <UiSelect v-model="editForm.status" label="状态" :options="statusOptions" />
        </div>
        <div class="form-row-2">
          <UiSelect v-model="editForm.departmentId" label="部门" :options="deptOptions" placeholder="选择部门" />
          <UiSelect v-model="editForm.positionId" label="岗位" :options="posOptions" placeholder="选择岗位" />
        </div>
        <div class="form-row-2">
          <UiInput v-model.trim="editForm.phone" label="手机号" />
          <UiInput v-model.trim="editForm.email" label="邮箱" />
        </div>
        <div class="action-row">
          <UiButton variant="primary" size="sm" type="submit" :loading="detailPending">保存基本信息</UiButton>
        </div>
      </form>

      <div v-else-if="detailTab === 'transfer'" class="form-stack">
        <div class="section-box">
          <h3>调岗办理</h3>
          <div class="form-row-2">
            <UiSelect v-model="transferForm.departmentId" label="目标部门" :options="deptOptions" placeholder="选择部门" />
            <UiSelect v-model="transferForm.positionId" label="目标岗位" :options="posOptions" placeholder="选择岗位" />
          </div>
          <UiInput v-model="transferForm.effectiveDate" label="生效日期" type="date" />
          <UiInput v-model.trim="transferForm.reason" label="调岗原因" placeholder="如 产线支援 / 晋升" />
          <div class="action-row">
            <UiButton variant="primary" size="sm" :loading="detailPending" @click="submitTransfer">确认调岗</UiButton>
          </div>
        </div>

        <div class="section-box">
          <h3>离职办理</h3>
          <UiInput v-model="resignForm.effectiveDate" label="离职日期" type="date" />
          <UiInput v-model.trim="resignForm.reason" label="离职原因" placeholder="填写离职说明" />
          <div class="action-row">
            <UiButton variant="danger" size="sm" :loading="detailPending" @click="submitResign">办理离职</UiButton>
          </div>
        </div>
      </div>

      <DataTable
        v-else-if="detailTab === 'changes'"
        :columns="changeColumns"
        :rows="selectedEmp.changes || []"
        compact
        :min-width="480"
        empty-title="暂无变动记录"
      />

      <form v-else class="form-stack" @submit.prevent="submitAccount">
        <p v-if="selectedEmp.userId || selectedEmp.username" class="notice">
          当前已关联系统账号：<strong class="mono">{{ selectedEmp.username || ('#' + selectedEmp.userId) }}</strong>
        </p>
        <UiInput v-model.trim="accountForm.username" label="登录用户名 *" required />
        <UiInput v-model="accountForm.password" label="初始密码（留空使用系统默认）" type="password" />
        <UiSelect v-model="accountForm.roleId" label="初始角色" :options="roleOptions" placeholder="选择角色" />
        <div class="action-row">
          <UiButton variant="primary" size="sm" type="submit" :loading="detailPending">开通并关联账号</UiButton>
        </div>
      </form>
    </div>
  </UiDrawer>

  <!-- Position Drawer -->
  <UiDrawer v-if="posOpen" :title="posEditing ? '编辑岗位' : '新增岗位'" @close="posOpen = false">
    <form id="pos-form" class="form-stack" @submit.prevent="savePos">
      <p v-if="posError" class="notice error">{{ posError }}</p>
      <UiInput v-model.trim="posForm.code" label="岗位编码 *" required placeholder="如 POS-OP" />
      <UiInput v-model.trim="posForm.name" label="岗位名称 *" required placeholder="如 数控操作员" />
      <UiInput v-model.trim="posForm.level" label="职级" placeholder="如 L1 / L2" />
      <label class="check-label"><input v-model="posForm.active" type="checkbox" /> 启用该岗位</label>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="posOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="pos-form" :loading="posPending">保存</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0, 0, 0, 0); }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.form-row-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.section-box { display: flex; flex-direction: column; gap: 10px; padding: 12px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--bg); }
.section-box h3 { font-size: 13px; font-weight: 600; }
</style>
