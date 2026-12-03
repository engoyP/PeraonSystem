<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { formatDate, kindLabels, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import { DataTable, FilterBar, PageHeader, UiButton, UiChart, UiPanel, UiStat, UiTabs, UiTag } from '../shared/ui'

const router = useRouter()

const filters = reactive({
  range: 'MONTH',
  startDate: '',
  endDate: '',
  stage: '',
  kind: '',
  assigneeId: ''
})

const rangeOptions = [
  { value: 'WEEK', label: '本周' },
  { value: 'MONTH', label: '本月' },
  { value: 'LAST_MONTH', label: '上月' },
  { value: 'CUSTOM', label: '自定义' }
]
const stageOptions = [
  { value: '', label: '全部阶段' },
  { value: 'WAITING_ACCEPTANCE', label: '品质接单' },
  { value: 'CONFIRMATION', label: '异常确认' },
  { value: 'RESPONSIBILITY', label: '异常责任划分' },
  { value: 'IMPROVEMENT', label: '异常改善' },
  { value: 'ARCHIVE_REVIEW', label: '结案归档' }
]
const kindOptions = [
  { value: '', label: '全部类型' },
  { value: 'COMPLAINT', label: '客诉' },
  { value: 'INTERNAL', label: '内部异常' }
]

const { data: options, load: loadOptions } = useLoad({ assignees: [] }, () => request('/quality/options'))

function buildQuery() {
  const params = new URLSearchParams()
  if (filters.range) params.set('range', filters.range)
  if (filters.range === 'CUSTOM') {
    if (filters.startDate) params.set('startDate', filters.startDate)
    if (filters.endDate) params.set('endDate', filters.endDate)
  }
  if (filters.stage) params.set('stage', filters.stage)
  if (filters.kind) params.set('kind', filters.kind)
  if (filters.assigneeId) params.set('assigneeId', filters.assigneeId)
  const qs = params.toString()
  return qs ? '?' + qs : ''
}

const { data, loading, error, load } = useLoad(
  {
    summary: { closedOverdueRate: 0, overdueTicketCount: 0, activeOverdueCount: 0, closedOverdueCount: 0 },
    stageChart: [],
    overdueTickets: [],
    activeOverdueItems: [],
    closedOverdueTickets: []
  },
  () => request('/quality/timing-monitor' + buildQuery())
)

onMounted(() => {
  loadOptions()
  load()
})

watch(() => [filters.range, filters.startDate, filters.endDate, filters.stage, filters.kind, filters.assigneeId], () => {
  if (filters.range === 'CUSTOM' && (!filters.startDate || !filters.endDate)) return
  page.value = 1
  load()
})

const chartOption = computed(() => {
  const rows = data.value?.stageChart || []
  const labels = rows.length ? rows.map(r => r.stageLabel) : ['品质接单', '异常确认', '异常责任划分', '异常改善', '结案归档']
  const allCounts = rows.length ? rows.map(r => r.allCount || 0) : [0, 0, 0, 0, 0]
  const closedCounts = rows.length ? rows.map(r => r.closedCount || 0) : [0, 0, 0, 0, 0]
  return {
    tooltip: { trigger: 'axis' },
    legend: { data: ['全部工单', '已结单'], bottom: 0 },
    grid: { left: 40, right: 20, top: 20, bottom: 40 },
    xAxis: { type: 'category', data: labels },
    yAxis: { type: 'value', minInterval: 1 },
    series: [
      { name: '全部工单', type: 'bar', data: allCounts, itemStyle: { color: '#1F4FD8' }, barMaxWidth: 28 },
      { name: '已结单', type: 'bar', data: closedCounts, itemStyle: { color: '#94A3B8' }, barMaxWidth: 28 }
    ]
  }
})

const activeTab = ref('overdueTickets')
const page = ref(1)
const pageSize = 10

const tabs = computed(() => [
  { value: 'overdueTickets', label: '超时反馈单(去重)', count: data.value?.overdueTickets?.length || 0 },
  { value: 'activeOverdueItems', label: '超时中待处理', count: data.value?.activeOverdueItems?.length || 0 },
  { value: 'closedOverdueTickets', label: '超时已结案', count: data.value?.closedOverdueTickets?.length || 0 }
])

watch(activeTab, () => { page.value = 1 })

const currentRows = computed(() => data.value?.[activeTab.value] || [])
const totalPages = computed(() => Math.max(1, Math.ceil(currentRows.value.length / pageSize)))
const pagedRows = computed(() => {
  const start = (page.value - 1) * pageSize
  return currentRows.value.slice(start, start + pageSize)
})

const columns = [
  { key: 'number', label: '反馈单号', width: 150, class: 'mono' },
  { key: 'title', label: '异常标题', minWidth: 200 },
  { key: 'kind', label: '类型', width: 90, format: v => kindLabels[v] || v || '—' },
  { key: 'stageLabel', label: '阶段', width: 120 },
  { key: 'assigneeName', label: '品质接收人', width: 110 },
  { key: 'deadlineAt', label: '截止时间', width: 150, class: 'num', format: v => v ? formatDate(v, true) : '—' },
  { key: 'overdueHours', label: '超时时长', width: 100, align: 'right', class: 'num', format: v => v != null ? `${v} 小时` : '—' }
]

function onRowClick(row) {
  if (row.ticketId || row.id) {
    router.push('/app/quality/' + (row.ticketId || row.id))
  }
}
</script>

<template>
  <PageHeader title="流程时效监控" description="各阶段时效达成与超时工单追踪" />

  <FilterBar>
    <label class="ui-field">
      <span class="ui-field-label">时间范围</span>
      <select v-model="filters.range">
        <option v-for="opt in rangeOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
      </select>
    </label>
    <template v-if="filters.range === 'CUSTOM'">
      <label class="ui-field">
        <span class="ui-field-label">开始日期</span>
        <input v-model="filters.startDate" type="date" />
      </label>
      <label class="ui-field">
        <span class="ui-field-label">结束日期</span>
        <input v-model="filters.endDate" type="date" />
      </label>
    </template>
    <label class="ui-field">
      <span class="ui-field-label">阶段</span>
      <select v-model="filters.stage">
        <option v-for="opt in stageOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
      </select>
    </label>
    <label class="ui-field">
      <span class="ui-field-label">工单类型</span>
      <select v-model="filters.kind">
        <option v-for="opt in kindOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
      </select>
    </label>
    <label class="ui-field">
      <span class="ui-field-label">品质接收人</span>
      <select v-model="filters.assigneeId">
        <option value="">全部人员</option>
        <option v-for="u in options.assignees" :key="u.id" :value="u.id">{{ u.displayName }}</option>
      </select>
    </label>
  </FilterBar>

  <LoadState :loading="loading" :error="error" @retry="load">
    <div class="stat-grid">
      <UiStat label="已结案工单超时率" :value="(data.summary?.closedOverdueRate ?? 0).toFixed(1)" unit="%" tone="amber" />
      <UiStat label="超时反馈单数(去重)" :value="data.summary?.overdueTicketCount ?? 0" tone="red" />
      <UiStat label="超时中待处理项数" :value="data.summary?.activeOverdueCount ?? 0" tone="red" />
      <UiStat label="超时已结案单数" :value="data.summary?.closedOverdueCount ?? 0" tone="default" />
    </div>

    <UiPanel title="各阶段超时项数">
      <UiChart :option="chartOption" :height="260" aria-label="各阶段超时项数柱状图" />
    </UiPanel>

    <UiPanel title="超时明细">
      <template #actions>
        <UiTabs v-model="activeTab" :tabs="tabs" />
      </template>
      <DataTable
        :columns="columns"
        :rows="pagedRows"
        clickable
        empty-title="暂无超时记录"
        @row-click="onRowClick"
      >
        <template #cell-stageLabel="{ value }">
          <UiTag tone="red">{{ value || '—' }}</UiTag>
        </template>
      </DataTable>
      <div v-if="currentRows.length > pageSize" class="pager">
        <span class="muted num" style="font-size: 12px">第 {{ page }} / {{ totalPages }} 页（共 {{ currentRows.length }} 条）</span>
        <div class="action-row">
          <UiButton size="sm" :disabled="page <= 1" @click="page--">上一页</UiButton>
          <UiButton size="sm" :disabled="page >= totalPages" @click="page++">下一页</UiButton>
        </div>
      </div>
    </UiPanel>
  </LoadState>
</template>

<style scoped>
.stat-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; }
.pager { display: flex; align-items: center; justify-content: space-between; margin-top: 12px; }
</style>
