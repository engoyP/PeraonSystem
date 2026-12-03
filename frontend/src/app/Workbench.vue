<script setup>
import { computed, onMounted } from 'vue'
import { can, formatDate, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import { PageHeader, UiButton, UiPanel, UiStat } from '../shared/ui'
import TicketTable from './TicketTable.vue'

const { data, loading, error, load } = useLoad(null, () => request('/quality/workbench'))
const mayReport = computed(() => can('quality.report.complaint') || can('quality.report.internal'))
const metrics = [
  { key: 'pendingAccept', label: '待接单', tone: 'amber', status: 'WAITING_ACCEPTANCE' },
  { key: 'pendingSupplement', label: '待补充', tone: 'blue', status: 'SUPPLEMENT' },
  { key: 'active', label: '处理中', tone: 'green' },
  { key: 'overdueMeasures', label: '逾期措施', tone: 'red' }
]
onMounted(load)
</script>

<template>
  <PageHeader title="工作台" description="我的待办与处理进度">
    <UiButton v-if="mayReport" variant="primary" icon="plus" to="/app/quality/new">提交异常</UiButton>
  </PageHeader>
  <LoadState :loading="loading" :error="error" @retry="load">
    <template v-if="data">
      <div class="stat-grid" aria-label="待办概览">
        <UiStat v-for="item in metrics" :key="item.key"
          :label="item.label"
          :value="data[item.key] ?? data.counts?.[item.key] ?? 0"
          :tone="item.tone"
          :to="item.status ? { path: '/app/quality', query: { status: item.status, mine: 'true' } } : undefined"
          link-text="查看明细" />
      </div>
      <div class="split-grid">
        <UiPanel title="我的异常单" flush>
          <template #actions>
            <UiButton variant="ghost" size="sm" icon-right="arrow" to="/app/quality">异常列表</UiButton>
          </template>
          <LoadState :empty="!(data.tickets || []).length" compact title="暂无异常单">
            <TicketTable :rows="(data.tickets || []).slice(0, 10)" compact />
          </LoadState>
        </UiPanel>
        <UiPanel title="待处理措施">
          <LoadState :empty="!(data.measures || []).length" compact title="暂无待处理措施">
            <div class="kv-list">
              <div v-for="measure in data.measures" :key="measure.id" class="kv-row">
                <div style="min-width: 0">
                  <RouterLink :to="'/app/quality/' + measure.ticketId">{{ measure.description }}</RouterLink>
                  <div class="muted" style="font-size: 12px">{{ measure.title }}</div>
                </div>
                <span class="muted num cell-nowrap" style="font-size: 12px">{{ formatDate(measure.dueDate) }}</span>
              </div>
            </div>
          </LoadState>
        </UiPanel>
      </div>
    </template>
  </LoadState>
</template>
