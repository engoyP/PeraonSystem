<script setup>
import { computed, onMounted, ref } from 'vue'
import { formatDate, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import { DataTable, FilterBar, PageHeader, UiButton, UiInput, UiPanel } from '../shared/ui'

const query = ref('')
const { data, loading, error, load } = useLoad([], () => request('/admin/audit'))
const visible = computed(() => data.value.filter(item => [item.actorName, item.action, item.entity, item.entityId].some(value => String(value ?? '').toLowerCase().includes(query.value.toLowerCase()))))
const columns = [
  { key: 'createdAt', label: '时间', width: 160, nowrap: true, sortable: true },
  { key: 'actorName', label: '操作者', width: 120 },
  { key: 'action', label: '动作', minWidth: 160 },
  { key: 'entity', label: '对象', width: 140 },
  { key: 'entityId', label: '记录编号', width: 110, align: 'right', nowrap: true }
]
onMounted(load)
</script>

<template>
  <PageHeader title="操作日志" description="查看系统配置及关键业务操作的审计记录。">
    <UiButton icon="refresh" @click="load">刷新</UiButton>
  </PageHeader>
  <FilterBar>
    <UiInput v-model.trim="query" class="filter-grow" label="搜索日志" icon="search" type="search" placeholder="操作者、动作或对象" />
  </FilterBar>
  <UiPanel flush>
    <DataTable :columns="columns" :rows="visible" :loading="loading" :error="error" empty-title="暂无操作日志" aria-label="审计日志" @retry="load">
      <template #cell-createdAt="{ row }"><span class="num">{{ formatDate(row.createdAt, true) }}</span></template>
      <template #cell-actorName="{ row }">{{ row.actorName || '系统' }}</template>
      <template #cell-action="{ row }"><span class="mono">{{ row.action }}</span></template>
      <template #cell-entityId="{ row }"><span class="num">{{ row.entityId || '—' }}</span></template>
    </DataTable>
  </UiPanel>
</template>
