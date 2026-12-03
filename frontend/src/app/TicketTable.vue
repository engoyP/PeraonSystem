<script setup>
import { computed } from 'vue'
import { formatDate, kindLabels } from '../shared/api'
import StatusBadge from '../shared/StatusBadge.vue'
import { DataTable } from '../shared/ui'

const props = defineProps({ rows: { type: Array, required: true }, compact: Boolean })
const columns = computed(() => [
  { key: 'title', label: '异常单', minWidth: 220 },
  { key: 'kind', label: '类型', width: 96, nowrap: true },
  { key: 'status', label: '状态', width: 108, nowrap: true },
  ...(!props.compact ? [{ key: 'categoryLabel', label: '分类', width: 120 }] : []),
  { key: 'assigneeName', label: '品质接收人', width: 110, nowrap: true },
  { key: 'createdAt', label: '提交日期', width: 110, align: 'right', nowrap: true, sortable: true }
])
</script>

<template>
  <DataTable :columns="columns" :rows="rows" :compact="compact" aria-label="异常单列表" :min-width="compact ? 520 : 680">
    <template #cell-title="{ row }">
      <RouterLink :to="'/app/quality/' + row.id" style="font-weight: 500">{{ row.title }}</RouterLink>
      <div class="muted num" style="font-size: 12px">
        {{ row.number || '待编号' }}<template v-if="row.productCode"> · {{ row.productCode }}</template>
      </div>
    </template>
    <template #cell-kind="{ row }">{{ kindLabels[row.kind] || row.kind }}</template>
    <template #cell-status="{ row }"><StatusBadge :value="row.status" /></template>
    <template #cell-categoryLabel="{ row }">{{ row.categoryLabel || row.categoryCode || '—' }}</template>
    <template #cell-assigneeName="{ row }">{{ row.assigneeName || '—' }}</template>
    <template #cell-createdAt="{ row }">{{ formatDate(row.createdAt) }}</template>
  </DataTable>
</template>
