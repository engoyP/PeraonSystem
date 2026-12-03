<script setup>
import { onMounted, ref } from 'vue'
import { errorMessage, post, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import StatusBadge from '../shared/StatusBadge.vue'
import { DataTable, PageHeader, UiButton, UiPanel } from '../shared/ui'

const { data, loading, error, load } = useLoad([], () => request('/admin/knowledge'))
const active = ref(null)
const message = ref('')
const failure = ref('')
const columns = [
  { key: 'title', label: '资料', minWidth: 200 },
  { key: 'version', label: '版本', width: 80, align: 'right', nowrap: true },
  { key: 'indexState', label: '状态', width: 100, nowrap: true },
  { key: 'chunks', label: '片段数', width: 90, align: 'right', nowrap: true },
  { key: 'indexError', label: '失败原因', minWidth: 180 },
  { key: 'actions', label: '操作', width: 90, align: 'right', nowrap: true }
]
onMounted(load)

async function retry(id) {
  active.value = id
  failure.value = ''
  message.value = ''
  try {
    await post('/admin/knowledge/' + id + '/retry')
    message.value = '索引任务已重新提交。'
    await load()
  } catch (err) { failure.value = errorMessage(err) }
  finally { active.value = null }
}
</script>

<template>
  <PageHeader title="知识库索引" description="查看已发布资料的索引进度与失败原因。">
    <UiButton icon="refresh" @click="load">刷新</UiButton>
  </PageHeader>
  <p v-if="message" class="notice ok" role="status">{{ message }}</p>
  <p v-if="failure" class="notice danger" role="alert">{{ failure }}</p>
  <UiPanel flush>
    <DataTable :columns="columns" :rows="data" :loading="loading" :error="error"
      empty-title="暂无知识索引" empty-description="发布资料后，可以在此查看索引状态。" aria-label="知识索引" @retry="load">
      <template #cell-title="{ row }">
        <strong>{{ row.title }}</strong>
        <div class="muted mono">{{ row.code }}</div>
      </template>
      <template #cell-version="{ row }"><span class="num">V{{ row.version }}</span></template>
      <template #cell-indexState="{ row }"><StatusBadge :value="row.indexState" /></template>
      <template #cell-chunks="{ row }"><span class="num">{{ row.chunks ?? '—' }}</span></template>
      <template #cell-indexError="{ row }"><span style="white-space: pre-wrap">{{ row.indexError || '—' }}</span></template>
      <template #cell-actions="{ row }">
        <UiButton v-if="['FAILED', 'SKIPPED', 'NOT_INDEXED'].includes(row.indexState)" size="sm" :loading="active === row.id" :disabled="active != null" @click="retry(row.id)">
          {{ active === row.id ? '重试中…' : '重试' }}
        </UiButton>
        <span v-else class="muted">—</span>
      </template>
    </DataTable>
  </UiPanel>
</template>
