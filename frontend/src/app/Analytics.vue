<script setup>
import { computed, onMounted, reactive } from 'vue'
import { request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import { baseGrid, palette } from '../shared/charts'
import LoadState from '../shared/LoadState.vue'
import { FilterBar, PageHeader, UiButton, UiChart, UiInput, UiPanel, UiSelect, UiStat } from '../shared/ui'

const filters = reactive({ from: '', to: '', product: '', category: '' })
const { data, loading, error, load } = useLoad(null, () => request('/analytics', { query: filters }))
const options = useLoad([], () => request('/dictionary', { query: { kind: 'category' } }))
const categoryOptions = computed(() => options.data.value.map(item => ({ value: item.code, label: item.label })))
const cards = [
  { key: 'total', label: '异常单数' },
  { key: 'closed', label: '已结案', tone: 'green' },
  { key: 'averageCloseHours', label: '平均结案时长', tone: 'amber', unit: '小时' },
  { key: 'overdueMeasures', label: '逾期措施', tone: 'red' }
]
const trend = computed(() => data.value?.trend || [])
const detail = computed(() => data.value?.detailsHref || '/app/quality')
const aiLink = computed(() => ({ path: '/app/assistant', query: {
  from: data.value?.from, to: data.value?.to, product: data.value?.filters?.product, category: data.value?.filters?.category,
  mode: 'METRICS', question: '解读当前筛选范围内的品质异常趋势和逾期改善措施。'
} }))

const trendOption = computed(() => baseGrid({
  xAxis: { type: 'category', data: trend.value.map(item => item.date) },
  yAxis: { type: 'value', minInterval: 1 },
  series: [{ name: '异常单数', type: 'bar', data: trend.value.map(item => Number(item.count)), itemStyle: { color: palette.brand } }]
}))

const categoryOption = computed(() => {
  const list = data.value?.byCategory || []
  return baseGrid({
    grid: { left: 8, right: 24, top: 12, bottom: 8, containLabel: true },
    xAxis: { type: 'value', minInterval: 1 },
    yAxis: { type: 'category', data: list.map(item => item.label), inverse: true },
    series: [{ name: '异常单数', type: 'bar', barMaxWidth: 18, data: list.map(item => Number(item.count)), itemStyle: { color: palette.brand } }]
  })
})

onMounted(async () => {
  options.load()
  const result = await load()
  if (result) { filters.from = result.from; filters.to = result.to }
})
function reset() {
  Object.assign(filters, { from: '', to: '', product: '', category: '' })
  load().then(result => { if (result) { filters.from = result.from; filters.to = result.to } })
}
</script>

<template>
  <PageHeader title="品质看板" description="查看异常趋势、结案效率与逾期措施。">
    <UiButton v-if="data" icon="sparkles" :to="aiLink">解释指标</UiButton>
  </PageHeader>
  <FilterBar show-submit submit-text="应用筛选" show-reset @submit="load" @reset="reset">
    <UiInput v-model="filters.from" label="开始日期" type="date" :max="filters.to || undefined" />
    <UiInput v-model="filters.to" label="结束日期" type="date" :min="filters.from || undefined" />
    <UiInput v-model.trim="filters.product" class="filter-grow" label="产品编号或名称" maxlength="100" placeholder="全部产品" />
    <UiSelect v-model="filters.category" label="异常分类" :options="categoryOptions" placeholder="全部分类" />
  </FilterBar>
  <LoadState :loading="loading" :error="error" @retry="load">
    <template v-if="data">
      <div class="stat-grid" aria-label="品质指标">
        <UiStat v-for="card in cards" :key="card.key" :label="card.label" :value="data[card.key]" :unit="card.unit" :tone="card.tone" />
      </div>
      <div class="split-grid">
        <UiPanel title="异常趋势" :description="data.from + ' 至 ' + data.to">
          <template #actions>
            <UiButton variant="ghost" size="sm" icon-right="arrow" :to="detail">查看明细</UiButton>
          </template>
          <LoadState :empty="!trend.some(item => item.count)" title="当前范围内暂无异常单" compact>
            <UiChart :option="trendOption" :height="240" aria-label="异常趋势图" />
          </LoadState>
        </UiPanel>
        <UiPanel title="异常分类">
          <LoadState :empty="!data.byCategory?.length" compact title="暂无分类数据">
            <UiChart :option="categoryOption" :height="240" aria-label="异常分类图" />
          </LoadState>
        </UiPanel>
      </div>
      <p class="notice warn">{{ data.note || '当前缺少同期检验数量，无法计算不良率。' }}</p>
    </template>
  </LoadState>
</template>
