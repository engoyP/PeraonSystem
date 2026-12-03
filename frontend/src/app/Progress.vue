<script setup>
import { computed, onMounted } from 'vue'
import { formatDate, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import { baseGrid, palette } from '../shared/charts'
import LoadState from '../shared/LoadState.vue'
import {
  DataTable, PageHeader, UiButton, UiChart, UiPanel, UiStat, UiTag
} from '../shared/ui'

const kpiLoad = useLoad(null, () => request('/production/kpi'))
const progressLoad = useLoad(null, () => request('/production/progress'))

const kpi = computed(() => kpiLoad.data.value || {})
const progress = computed(() => progressLoad.data.value || {})

const pct = v => (v == null ? '—' : Number(v).toFixed(1))

const statusChartOption = computed(() => {
  const items = progress.value.statusBreakdown || kpi.value.statusBreakdown || []
  return {
    tooltip: { trigger: 'item' },
    legend: { bottom: 0 },
    series: [{
      type: 'pie',
      radius: ['45%', '70%'],
      center: ['50%', '44%'],
      label: { show: false },
      data: items.map(i => ({ name: i.label || i.status, value: Number(i.count || 0) }))
    }]
  }
})

const wipChartOption = computed(() => {
  const items = progress.value.wipByWorkCenter || []
  return baseGrid({
    xAxis: { type: 'category', data: items.map(i => i.workCenterName || i.name) },
    yAxis: { type: 'value', minInterval: 1 },
    series: [{
      name: '在制工序数',
      type: 'bar',
      barMaxWidth: 28,
      data: items.map(i => Number(i.wipCount ?? i.count ?? 0)),
      itemStyle: { color: palette.brand }
    }]
  })
})

const downtimeChartOption = computed(() => {
  const items = progress.value.downtimeTopReasons || kpi.value.downtimeTopReasons || []
  return baseGrid({
    grid: { left: 8, right: 24, top: 12, bottom: 8, containLabel: true },
    xAxis: { type: 'value', minInterval: 1 },
    yAxis: { type: 'category', data: items.map(i => i.reason), inverse: true },
    series: [{
      name: '停机分钟',
      type: 'bar',
      barMaxWidth: 18,
      data: items.map(i => Number(i.minutes ?? i.totalMinutes ?? 0)),
      itemStyle: { color: palette.warning }
    }]
  })
})

const riskRows = computed(() => progress.value.dueDateRisks || progress.value.risks || [])
const riskColumns = [
  { key: 'planNo', label: '计划单号', width: 150, nowrap: true },
  { key: 'productName', label: '产品', minWidth: 150 },
  { key: 'dueDate', label: '交期', width: 112, format: v => formatDate(v) },
  { key: 'completionRate', label: '完成率', width: 96, align: 'right', format: v => v == null ? '—' : `${Number(v).toFixed(1)}%` },
  { key: 'riskLevel', label: '风险等级', width: 100, nowrap: true },
  { key: 'reason', label: '风险说明', minWidth: 180 }
]

const riskTone = level => ({ HIGH: 'red', MEDIUM: 'amber', LOW: 'blue' }[level] || 'neutral')
const riskLabel = level => ({ HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险' }[level] || level || '—')

function refresh() {
  kpiLoad.load()
  progressLoad.load()
}

onMounted(refresh)
</script>

<template>
  <PageHeader title="生产进度" description="监控计划达成率、一次合格率、在制品分布与交期风险预警。">
    <UiButton variant="secondary" @click="refresh">刷新数据</UiButton>
  </PageHeader>

  <LoadState :loading="kpiLoad.loading.value && !kpiLoad.data.value" :error="kpiLoad.error.value" @retry="refresh">
    <div class="stat-grid" aria-label="生产核心指标">
      <UiStat label="计划达成率" :value="pct(kpi.planAttainmentRate)" unit="%" tone="blue" />
      <UiStat label="一次合格率 (FPY)" :value="pct(kpi.fpy)" unit="%" tone="green" />
      <UiStat label="人均产出" :value="kpi.outputPerPerson ?? '—'" unit="件" />
      <UiStat label="在岗操作员" :value="kpi.activeOperators ?? '—'" unit="人" />
    </div>

    <div class="charts-grid">
      <UiPanel title="计划状态分布">
        <UiChart :option="statusChartOption" :height="240" aria-label="计划状态分布图" />
      </UiPanel>
      <UiPanel title="各工作中心在制品 (WIP)">
        <UiChart :option="wipChartOption" :height="240" aria-label="工作中心在制品图" />
      </UiPanel>
      <UiPanel title="停机原因排行 (分钟)">
        <UiChart :option="downtimeChartOption" :height="240" aria-label="停机原因排行图" />
      </UiPanel>
    </div>

    <UiPanel title="交期风险清单" flush>
      <DataTable
        :columns="riskColumns"
        :rows="riskRows"
        :loading="progressLoad.loading.value"
        :error="progressLoad.error.value"
        empty-title="当前无交期风险计划"
        @retry="progressLoad.load"
      >
        <template #cell-planNo="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-riskLevel="{ value }">
          <UiTag :tone="riskTone(value)" dot>{{ riskLabel(value) }}</UiTag>
        </template>
      </DataTable>
    </UiPanel>
  </LoadState>
</template>

<style scoped>
.charts-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; margin-bottom: 16px; }
@media (max-width: 1080px) { .charts-grid { grid-template-columns: 1fr; } }
</style>
