<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, formatDate, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import {
  DataTable, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiSelect, UiTag
} from '../shared/ui'

const notice = ref('')
const matrixLoad = useLoad(null, () => request('/workforce/skill-matrix'))

const skills = computed(() => matrixLoad.data.value?.skills || [])
const employees = computed(() => matrixLoad.data.value?.employees || [])
const expiringCerts = computed(() => matrixLoad.data.value?.expiringCertificates || matrixLoad.data.value?.expiringCerts || [])

const levelLabels = {
  0: '0 · 未掌握',
  1: '1 · 见习',
  2: '2 · 独立操作',
  3: '3 · 熟练',
  4: '4 · 导师'
}
const levelOptions = Object.entries(levelLabels).map(([value, label]) => ({ value: Number(value), label }))

function getCell(emp, skillId) {
  if (emp.skills && !Array.isArray(emp.skills)) {
    const v = emp.skills[skillId] ?? emp.skills[String(skillId)]
    if (typeof v === 'object' && v !== null) return v
    return { level: Number(v || 0) }
  }
  const found = (emp.skills || []).find(s => String(s.skillId ?? s.id) === String(skillId))
  return found || { level: 0 }
}

// Update employee skill drawer
const cellOpen = ref(false)
const cellPending = ref(false)
const cellError = ref('')
const activeEmp = ref(null)
const activeSkill = ref(null)
const cellForm = reactive({ level: 0, certificateNo: '', expiresAt: '' })

function openCell(emp, skill) {
  activeEmp.value = emp
  activeSkill.value = skill
  const current = getCell(emp, skill.id)
  Object.assign(cellForm, {
    level: Number(current.level ?? 0),
    certificateNo: current.certificateNo || '',
    expiresAt: current.expiresAt || ''
  })
  cellError.value = ''
  cellOpen.value = true
}

async function saveCell() {
  if (!activeEmp.value || !activeSkill.value) return
  cellPending.value = true
  cellError.value = ''
  try {
    await put(`/workforce/employees/${activeEmp.value.id}/skills`, {
      skillId: activeSkill.value.id,
      level: Number(cellForm.level),
      certificateNo: cellForm.certificateNo.trim() || null,
      expiresAt: cellForm.expiresAt || null
    })
    cellOpen.value = false
    notice.value = `已更新 ${activeEmp.value.name} 的「${activeSkill.value.name}」技能等级。`
    await matrixLoad.load()
  } catch (e) {
    cellError.value = errorMessage(e)
  } finally {
    cellPending.value = false
  }
}

// Create skill definition drawer
const skillOpen = ref(false)
const skillPending = ref(false)
const skillError = ref('')
const skillForm = reactive({ code: '', name: '', category: '', requiresCertificate: false })

function openCreateSkill() {
  Object.assign(skillForm, { code: '', name: '', category: '', requiresCertificate: false })
  skillError.value = ''
  skillOpen.value = true
}

async function saveSkill() {
  if (!skillForm.code.trim() || !skillForm.name.trim()) {
    skillError.value = '请填写技能编码与名称。'
    return
  }
  skillPending.value = true
  skillError.value = ''
  try {
    await post('/workforce/skills', skillForm)
    skillOpen.value = false
    notice.value = '技能定义已新增。'
    await matrixLoad.load()
  } catch (e) {
    skillError.value = errorMessage(e)
  } finally {
    skillPending.value = false
  }
}

const certColumns = [
  { key: 'employeeName', label: '员工', width: 120 },
  { key: 'skillName', label: '技能/资格', minWidth: 140 },
  { key: 'certificateNo', label: '证书编号', width: 140 },
  { key: 'expiresAt', label: '到期日期', width: 120, format: v => formatDate(v) },
  { key: 'status', label: '状态', width: 100, nowrap: true }
]

onMounted(matrixLoad.load)
</script>

<template>
  <PageHeader title="技能矩阵" description="查看员工技能等级热力矩阵（0-4 级）、更新上岗资格证书并跟踪即将到期证书。">
    <UiButton variant="primary" icon="plus" @click="openCreateSkill">新增技能定义</UiButton>
  </PageHeader>

  <p v-if="notice" class="notice">{{ notice }}</p>

  <LoadState :loading="matrixLoad.loading.value" :error="matrixLoad.error.value" @retry="matrixLoad.load">
    <UiPanel title="员工 × 技能矩阵（点击单元格修改）" flush>
      <div class="matrix-scroll">
        <table class="matrix-table">
          <thead>
            <tr>
              <th class="emp-col">员工</th>
              <th v-for="s in skills" :key="s.id" class="skill-col">
                <div>{{ s.name }}</div>
                <div class="muted mono">{{ s.code }}</div>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="emp in employees" :key="emp.id">
              <td class="emp-cell">
                <strong>{{ emp.name }}</strong>
                <span class="muted mono">{{ emp.employeeNo }}</span>
              </td>
              <td v-for="s in skills" :key="s.id" class="level-cell">
                <button
                  type="button"
                  class="level-btn num"
                  :class="'lv-' + (getCell(emp, s.id).level || 0)"
                  @click="openCell(emp, s)"
                >
                  L{{ getCell(emp, s.id).level || 0 }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </UiPanel>

    <UiPanel title="即将到期 / 已过期证书预警" flush style="margin-top: 16px;">
      <DataTable
        :columns="certColumns"
        :rows="expiringCerts"
        compact
        empty-title="当前无即将到期证书"
      >
        <template #cell-status="{ row }">
          <UiTag :tone="row.expired ? 'red' : 'amber'" dot>{{ row.expired ? '已过期' : '即将到期' }}</UiTag>
        </template>
      </DataTable>
    </UiPanel>
  </LoadState>

  <!-- Update Employee Skill Drawer -->
  <UiDrawer
    v-if="cellOpen && activeEmp && activeSkill"
    :title="`更新技能 · ${activeEmp.name}`"
    :subtitle="`技能：${activeSkill.name} (${activeSkill.code})`"
    @close="cellOpen = false"
  >
    <form id="cell-skill-form" class="form-stack" @submit.prevent="saveCell">
      <p v-if="cellError" class="notice error">{{ cellError }}</p>
      <UiSelect v-model="cellForm.level" label="技能等级 (0-4)" :options="levelOptions" />
      <UiInput v-model.trim="cellForm.certificateNo" label="资格证书编号（选填）" placeholder="如 CERT-2026-001" />
      <UiInput v-model="cellForm.expiresAt" label="证书到期日期（选填）" type="date" />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="cellOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="cell-skill-form" :loading="cellPending">保存</UiButton>
    </template>
  </UiDrawer>

  <!-- Create Skill Definition Drawer -->
  <UiDrawer v-if="skillOpen" title="新增技能定义" @close="skillOpen = false">
    <form id="new-skill-form" class="form-stack" @submit.prevent="saveSkill">
      <p v-if="skillError" class="notice error">{{ skillError }}</p>
      <UiInput v-model.trim="skillForm.code" label="技能编码 *" required placeholder="如 SK-CNC" />
      <UiInput v-model.trim="skillForm.name" label="技能名称 *" required placeholder="如 数控车床操作" />
      <UiInput v-model.trim="skillForm.category" label="分类" placeholder="如 机加 / 焊接 / 检验" />
      <label class="check-label"><input v-model="skillForm.requiresCertificate" type="checkbox" /> 上岗需持有效资格证书</label>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="skillOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="new-skill-form" :loading="skillPending">创建</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.matrix-scroll { overflow-x: auto; }
.matrix-table { width: 100%; border-collapse: collapse; min-width: 680px; }
.matrix-table th, .matrix-table td { border: 1px solid var(--line); padding: 6px 8px; }
.matrix-table th { background: var(--bg); font-weight: 600; text-align: center; }
.emp-col, .emp-cell { text-align: left !important; min-width: 150px; background: var(--surface); }
.emp-cell { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.skill-col { min-width: 100px; }
.level-cell { text-align: center; padding: 4px; }
.level-btn {
  width: 100%; min-width: 48px; padding: 5px 8px; border-radius: var(--radius-sm);
  border: 1px solid var(--line); cursor: pointer; font-weight: 600; font-size: 12px;
}
.lv-0 { background: var(--bg); color: var(--ink-400); }
.lv-1 { background: #EEF2FD; color: #344054; border-color: #C9D6F7; }
.lv-2 { background: #D7E2FB; color: #1942B8; border-color: #A6BEF5; }
.lv-3 { background: #6C8EE8; color: #FFFFFF; border-color: #4F76DF; }
.lv-4 { background: #1F4FD8; color: #FFFFFF; border-color: #1942B8; }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
</style>
