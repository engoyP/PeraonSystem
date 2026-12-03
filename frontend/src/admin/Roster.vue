<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import {
  DataTable, FilterBar, PageHeader, UiButton, UiDrawer,
  UiInput, UiPanel, UiSelect, UiTabs, UiTag
} from '../shared/ui'

function isoDate(d) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

function getMonday(date = new Date()) {
  const d = new Date(date)
  const day = d.getDay()
  const diff = d.getDate() - day + (day === 0 ? -6 : 1)
  d.setDate(diff)
  return d
}

const activeTab = ref('calendar')
const tabs = [
  { value: 'calendar', label: '排班日历' },
  { value: 'teams', label: '班组管理' },
  { value: 'performance', label: '绩效汇总' }
]

const notice = ref('')
const weekStart = ref(isoDate(getMonday()))
const weekDates = computed(() => {
  const start = new Date(weekStart.value)
  return Array.from({ length: 7 }, (_, i) => {
    const d = new Date(start)
    d.setDate(start.getDate() + i)
    return isoDate(d)
  })
})

const rosterLoad = useLoad(null, () => request('/workforce/roster', {
  query: { from: weekDates.value[0], to: weekDates.value[6] }
}))
const teamsLoad = useLoad([], async () => {
  const res = await request('/workforce/teams')
  return Array.isArray(res) ? res : (res?.items || [])
})
const empLoad = useLoad([], async () => {
  const res = await request('/workforce/employees', { query: { status: 'ACTIVE' } })
  return Array.isArray(res) ? res : (res?.items || [])
})

const rosterEntries = computed(() => {
  const d = rosterLoad.data.value
  return Array.isArray(d) ? d : (d?.entries || d?.items || [])
})
const conflicts = computed(() => rosterLoad.data.value?.conflicts || [])

function entriesFor(teamId, date) {
  return rosterEntries.value.filter(e => String(e.teamId) === String(teamId) && e.shiftDate === date)
}

const copyPending = ref(false)
async function copyPreviousWeek() {
  copyPending.value = true
  notice.value = ''
  try {
    const prev = new Date(weekStart.value)
    prev.setDate(prev.getDate() - 7)
    const res = await post('/workforce/roster/copy-week', {
      sourceWeekStart: isoDate(prev),
      targetWeekStart: weekStart.value
    })
    notice.value = res?.message || '已复制上周排班至本周。'
    await rosterLoad.load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    copyPending.value = false
  }
}

// Add roster entry drawer
const entryOpen = ref(false)
const entryPending = ref(false)
const entryError = ref('')
const entryForm = reactive({ teamId: '', shiftDate: '', shiftCode: 'DAY', employeeId: '', note: '' })

function openAddEntry(teamId = '', shiftDate = '') {
  Object.assign(entryForm, {
    teamId: teamId ? String(teamId) : '',
    shiftDate: shiftDate || weekDates.value[0],
    shiftCode: 'DAY',
    employeeId: '',
    note: ''
  })
  entryError.value = ''
  entryOpen.value = true
}

async function saveEntry() {
  if (!entryForm.teamId || !entryForm.shiftDate) {
    entryError.value = '请选择班组与排班日期。'
    return
  }
  entryPending.value = true
  entryError.value = ''
  try {
    await post('/workforce/roster', {
      teamId: Number(entryForm.teamId),
      shiftDate: entryForm.shiftDate,
      shiftCode: entryForm.shiftCode,
      employeeId: entryForm.employeeId ? Number(entryForm.employeeId) : null,
      note: entryForm.note.trim() || null
    })
    entryOpen.value = false
    notice.value = '排班记录已添加。'
    await rosterLoad.load()
  } catch (e) {
    entryError.value = errorMessage(e)
  } finally {
    entryPending.value = false
  }
}

async function deleteEntry(id) {
  try {
    await request('/workforce/roster/' + id, { method: 'DELETE' })
    notice.value = '排班记录已删除。'
    await rosterLoad.load()
  } catch (e) {
    notice.value = errorMessage(e)
  }
}

// Teams CRUD
const teamColumns = [
  { key: 'code', label: '班组编码', width: 130, nowrap: true },
  { key: 'name', label: '班组名称', minWidth: 160 },
  { key: 'leaderName', label: '班组长', width: 120 },
  { key: 'memberCount', label: '人数', width: 80, align: 'right' },
  { key: 'actions', label: '操作', width: 90, align: 'right', nowrap: true }
]

const teamOpen = ref(false)
const teamPending = ref(false)
const teamError = ref('')
const teamEditing = ref(null)
const teamForm = reactive({ code: '', name: '', leaderId: '', memberIds: [] })

function openTeam(item = null) {
  teamEditing.value = item
  Object.assign(teamForm, {
    code: item?.code || '',
    name: item?.name || '',
    leaderId: item?.leaderId ? String(item.leaderId) : '',
    memberIds: (item?.memberIds || item?.members?.map(m => m.id) || []).map(Number)
  })
  teamError.value = ''
  teamOpen.value = true
}

function toggleMember(id) {
  const idx = teamForm.memberIds.indexOf(id)
  if (idx >= 0) teamForm.memberIds.splice(idx, 1)
  else teamForm.memberIds.push(id)
}

async function saveTeam() {
  if (!teamForm.code.trim() || !teamForm.name.trim()) {
    teamError.value = '请填写班组编码与名称。'
    return
  }
  teamPending.value = true
  teamError.value = ''
  try {
    const payload = {
      code: teamForm.code.trim(),
      name: teamForm.name.trim(),
      leaderId: teamForm.leaderId ? Number(teamForm.leaderId) : null,
      memberIds: teamForm.memberIds
    }
    if (teamEditing.value?.id) await put('/workforce/teams/' + teamEditing.value.id, payload)
    else await post('/workforce/teams', payload)
    teamOpen.value = false
    notice.value = teamEditing.value ? '班组已更新。' : '班组已创建。'
    await teamsLoad.load()
  } catch (e) {
    teamError.value = errorMessage(e)
  } finally {
    teamPending.value = false
  }
}

// Performance summary
const perfFilters = reactive({
  groupBy: 'EMPLOYEE',
  from: weekDates.value[0],
  to: weekDates.value[6]
})
const perfLoad = useLoad([], async () => {
  const res = await request('/workforce/performance', { query: perfFilters })
  return Array.isArray(res) ? res : (res?.items || [])
})

const perfColumns = computed(() => [
  { key: 'name', label: perfFilters.groupBy === 'TEAM' ? '班组' : '员工', minWidth: 150 },
  { key: 'goodQty', label: '良品数', width: 100, align: 'right', sortable: true },
  { key: 'scrapQty', label: '报废数', width: 100, align: 'right', sortable: true },
  { key: 'reworkQty', label: '返工数', width: 100, align: 'right' },
  { key: 'fpy', label: '合格率', width: 100, align: 'right', format: v => v == null ? '—' : `${Number(v).toFixed(1)}%` },
  { key: 'workMinutes', label: '工时(分)', width: 100, align: 'right' }
])

const teamOptions = computed(() => teamsLoad.data.value.map(t => ({ value: String(t.id), label: t.name })))
const empOptions = computed(() => empLoad.data.value.map(e => ({ value: String(e.id), label: `${e.employeeNo} ${e.name}` })))
const shiftOptions = [
  { value: 'DAY', label: '白班 (DAY)' },
  { value: 'NIGHT', label: '夜班 (NIGHT)' },
  { value: 'MID', label: '中班 (MID)' }
]

onMounted(() => {
  teamsLoad.load()
  empLoad.load()
  rosterLoad.load()
  perfLoad.load()
})
</script>

<template>
  <PageHeader title="班组排班" description="管理周排班日历、冲突校验、班组成员配置以及员工/班组绩效汇总。">
    <template v-if="activeTab === 'calendar'">
      <UiButton variant="secondary" :loading="copyPending" @click="copyPreviousWeek">复制上周排班</UiButton>
      <UiButton variant="primary" icon="plus" @click="openAddEntry()">新增排班</UiButton>
    </template>
    <UiButton v-else-if="activeTab === 'teams'" variant="primary" icon="plus" @click="openTeam()">新增班组</UiButton>
  </PageHeader>

  <UiTabs v-model="activeTab" :tabs="tabs" />
  <p v-if="notice" class="notice">{{ notice }}</p>

  <!-- Tab 1: Calendar -->
  <template v-if="activeTab === 'calendar'">
    <FilterBar show-submit submit-text="切换周次" @submit="rosterLoad.load">
      <UiInput v-model="weekStart" label="周一日期" type="date" />
    </FilterBar>

    <div v-if="conflicts.length" class="conflict-banner">
      <strong>排班冲突预警（{{ conflicts.length }} 项）</strong>
      <ul>
        <li v-for="(c, idx) in conflicts" :key="idx">
          <UiTag :tone="c.type === 'DOUBLE_BOOKING' ? 'red' : 'amber'">{{ c.type }}</UiTag>
          <span>{{ c.message || `${c.employeeName || ''} ${c.shiftDate || ''}` }}</span>
        </li>
      </ul>
    </div>

    <LoadState :loading="rosterLoad.loading.value" :error="rosterLoad.error.value" @retry="rosterLoad.load">
      <UiPanel flush>
        <div class="cal-scroll">
          <table class="cal-table">
            <thead>
              <tr>
                <th class="team-col">班组</th>
                <th v-for="d in weekDates" :key="d" class="num">{{ d }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="team in teamsLoad.data.value" :key="team.id">
                <td class="team-cell">
                  <strong>{{ team.name }}</strong>
                  <div class="muted mono">{{ team.code }}</div>
                </td>
                <td v-for="d in weekDates" :key="d" class="cal-cell">
                  <div class="entry-list">
                    <div v-for="entry in entriesFor(team.id, d)" :key="entry.id" class="entry-chip">
                      <span>{{ entry.shiftCode }} {{ entry.employeeName || '整班' }}</span>
                      <button type="button" class="del-btn" aria-label="删除" @click="deleteEntry(entry.id)">×</button>
                    </div>
                  </div>
                  <button type="button" class="add-cell-btn" @click="openAddEntry(team.id, d)">+ 排班</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </UiPanel>
    </LoadState>
  </template>

  <!-- Tab 2: Teams -->
  <template v-else-if="activeTab === 'teams'">
    <UiPanel flush>
      <DataTable
        :columns="teamColumns"
        :rows="teamsLoad.data.value"
        :loading="teamsLoad.loading.value"
        :error="teamsLoad.error.value"
        empty-title="暂无班组"
        @retry="teamsLoad.load"
      >
        <template #cell-code="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-memberCount="{ row }">{{ row.memberCount ?? row.members?.length ?? 0 }}</template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click="openTeam(row)">编辑</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </template>

  <!-- Tab 3: Performance -->
  <template v-else>
    <FilterBar show-submit submit-text="查询绩效" @submit="perfLoad.load">
      <UiSelect
        v-model="perfFilters.groupBy"
        label="汇总维度"
        :options="[{ value: 'EMPLOYEE', label: '按员工 (EMPLOYEE)' }, { value: 'TEAM', label: '按班组 (TEAM)' }]"
      />
      <UiInput v-model="perfFilters.from" label="开始日期" type="date" />
      <UiInput v-model="perfFilters.to" label="结束日期" type="date" />
    </FilterBar>
    <UiPanel flush>
      <DataTable
        :columns="perfColumns"
        :rows="perfLoad.data.value"
        :loading="perfLoad.loading.value"
        :error="perfLoad.error.value"
        empty-title="当前时间范围内暂无绩效数据"
        @retry="perfLoad.load"
      />
    </UiPanel>
  </template>

  <!-- Add Roster Entry Drawer -->
  <UiDrawer v-if="entryOpen" title="新增排班" @close="entryOpen = false">
    <form id="roster-entry-form" class="form-stack" @submit.prevent="saveEntry">
      <p v-if="entryError" class="notice error">{{ entryError }}</p>
      <UiSelect v-model="entryForm.teamId" label="班组 *" :options="teamOptions" placeholder="选择班组" />
      <UiInput v-model="entryForm.shiftDate" label="排班日期 *" type="date" required />
      <UiSelect v-model="entryForm.shiftCode" label="班次" :options="shiftOptions" />
      <UiSelect v-model="entryForm.employeeId" label="指定员工（选填，留空为整班）" :options="empOptions" placeholder="整班排班" />
      <UiInput v-model.trim="entryForm.note" label="备注" />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="entryOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="roster-entry-form" :loading="entryPending">保存</UiButton>
    </template>
  </UiDrawer>

  <!-- Team Drawer -->
  <UiDrawer v-if="teamOpen" :title="teamEditing ? '编辑班组' : '新增班组'" @close="teamOpen = false">
    <form id="team-form" class="form-stack" @submit.prevent="saveTeam">
      <p v-if="teamError" class="notice error">{{ teamError }}</p>
      <UiInput v-model.trim="teamForm.code" label="班组编码 *" required placeholder="如 TEAM-A" />
      <UiInput v-model.trim="teamForm.name" label="班组名称 *" required placeholder="如 机加一班" />
      <UiSelect v-model="teamForm.leaderId" label="班组长" :options="empOptions" placeholder="选择班组长" />
      <div>
        <span class="ui-field-label">班组成员</span>
        <div class="member-box">
          <label v-for="e in empLoad.data.value" :key="e.id" class="check-label">
            <input type="checkbox" :checked="teamForm.memberIds.includes(e.id)" @change="toggleMember(e.id)" />
            {{ e.employeeNo }} {{ e.name }}
          </label>
        </div>
      </div>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="teamOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="team-form" :loading="teamPending">保存</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.conflict-banner {
  padding: 10px 12px; margin-bottom: 12px; border: 1px solid var(--danger-line);
  background: var(--danger-bg); border-radius: var(--radius); color: var(--danger);
}
.conflict-banner ul { margin: 6px 0 0; padding-left: 16px; display: flex; flex-direction: column; gap: 4px; }
.conflict-banner li { display: flex; align-items: center; gap: 8px; }
.cal-scroll { overflow-x: auto; }
.cal-table { width: 100%; border-collapse: collapse; min-width: 820px; }
.cal-table th, .cal-table td { border: 1px solid var(--line); padding: 8px; vertical-align: top; }
.cal-table th { background: var(--bg); font-weight: 600; text-align: left; }
.team-col, .team-cell { width: 150px; min-width: 150px; background: var(--surface); }
.cal-cell { min-width: 120px; background: var(--surface); }
.entry-list { display: flex; flex-direction: column; gap: 4px; margin-bottom: 6px; }
.entry-chip {
  display: flex; align-items: center; justify-content: space-between; gap: 6px;
  padding: 4px 6px; border: 1px solid var(--brand-line); background: var(--brand-soft);
  border-radius: var(--radius-sm); font-size: 12px;
}
.del-btn { border: none; background: transparent; cursor: pointer; color: var(--ink-500); padding: 0 2px; }
.del-btn:hover { color: var(--danger); }
.add-cell-btn { border: 1px dashed var(--line); background: transparent; width: 100%; padding: 3px; font-size: 11px; color: var(--ink-500); border-radius: var(--radius-sm); cursor: pointer; }
.add-cell-btn:hover { border-color: var(--brand); color: var(--brand); }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.member-box { max-height: 220px; overflow-y: auto; border: 1px solid var(--line); border-radius: var(--radius-sm); padding: 8px; display: flex; flex-direction: column; gap: 6px; margin-top: 4px; }
</style>
