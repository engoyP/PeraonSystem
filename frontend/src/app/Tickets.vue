<script setup>
import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { can, errorMessage, formatDate, kindLabels, post, request, statusLabels } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import { FilterBar, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiSelect, UiTag } from '../shared/ui'
import TicketTable from './TicketTable.vue'

const route = useRoute()
const router = useRouter()
const filters = reactive({ search: '', kind: '', status: '', mine: false })
const statuses = ['WAITING_ACCEPTANCE', 'SUPPLEMENT', 'CONFIRMATION', 'RESPONSIBILITY', 'IMPROVEMENT', 'ARCHIVE_REVIEW', 'CLOSED']
const statusOptions = statuses.map(code => ({ value: code, label: statusLabels[code] }))
const mayReport = computed(() => can('quality.report.complaint') || can('quality.report.internal'))
const mayExport = computed(() => can('quality.export'))
const pageSize = 50
const page = computed(() => Math.max(1, Number(route.query.page) || 1))
const { data, loading, error, load } = useLoad([], () => request('/quality/tickets', {
  query: { ...filters, from: route.query.from, to: route.query.to, product: route.query.product, category: route.query.category,
    limit: pageSize + 1, offset: (page.value - 1) * pageSize }
}))
watch(() => route.fullPath, () => {
  filters.search = String(route.query.search || '')
  filters.kind = String(route.query.kind || '')
  filters.status = String(route.query.status || '')
  filters.mine = route.query.mine === 'true'
  load()
}, { immediate: true })
function apply() {
  const query = { ...route.query, ...filters, mine: filters.mine ? 'true' : undefined, page: undefined, reassigned: undefined }
  const target = { path: '/app/quality', query }
  if (router.resolve(target).fullPath === route.fullPath) load()
  else router.replace(target)
}
function reset() {
  router.replace('/app/quality')
}

// 批量异步图文导出
const exportDrawer = ref(false)
const exportBusy = ref(false)
const exportError = ref('')
const exportNotice = ref('')
const exportJobs = ref([])
let pollTimer = null

const jobStatusMap = {
  PENDING: { label: '排队中', tone: 'neutral' },
  RUNNING: { label: '生成中', tone: 'blue' },
  DONE: { label: '已完成', tone: 'success' },
  FAILED: { label: '失败', tone: 'danger' }
}

async function loadExports() {
  if (!mayExport.value) return
  try {
    exportJobs.value = await request('/quality/exports')
    const hasActive = exportJobs.value.some(j => j.status === 'PENDING' || j.status === 'RUNNING')
    if (hasActive && !pollTimer) {
      pollTimer = setInterval(loadExports, 3000)
    } else if (!hasActive && pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  } catch (e) {
    exportError.value = errorMessage(e)
  }
}

async function openExportDrawer() {
  exportDrawer.value = true
  exportError.value = ''
  exportNotice.value = ''
  await loadExports()
}

async function submitBatchExport() {
  exportBusy.value = true
  exportError.value = ''
  exportNotice.value = ''
  try {
    const res = await post('/quality/exports', {
      kind: filters.kind || null,
      status: filters.status || null,
      search: filters.search || null,
      from: route.query.from || null,
      to: route.query.to || null
    })
    exportNotice.value = res.reused
      ? `已有相同条件的导出任务 #${res.id} 正在处理中，已自动复用。`
      : `已提交异步导出任务 #${res.id}（最多 50 单 / 100 图），生成后可在此下载。`
    await loadExports()
  } catch (e) {
    exportError.value = errorMessage(e)
  } finally {
    exportBusy.value = false
  }
}

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
})
</script>

<template>
  <PageHeader title="异常反馈" description="客诉与内部异常处理记录">
    <div class="action-row">
      <UiButton v-if="mayExport" variant="secondary" icon="download" @click="openExportDrawer">批量导出 Excel</UiButton>
      <UiButton v-if="mayReport" variant="primary" icon="plus" to="/app/quality/new">提交异常</UiButton>
    </div>
  </PageHeader>
  <p v-if="route.query.reassigned" class="notice ok" role="status">异常单已改派。</p>
  <FilterBar show-submit show-reset reset-text="清除" @submit="apply" @reset="reset">
    <UiInput v-model="filters.search" class="filter-grow" label="搜索" icon="search" type="search" maxlength="100" placeholder="标题或异常编号" />
    <UiSelect v-model="filters.kind" label="异常类型" :options="kindLabels" placeholder="全部类型" />
    <UiSelect v-model="filters.status" label="处理状态" :options="statusOptions" placeholder="全部状态" />
    <label class="check-label" style="height: 32px"><input v-model="filters.mine" type="checkbox" />仅看与我相关</label>
  </FilterBar>
  <p v-if="route.query.from || route.query.to || route.query.product || route.query.category" class="notice">
    指标明细 · {{ route.query.from || '不限' }} 至 {{ route.query.to || '不限' }}<template v-if="route.query.product"> · 产品 {{ route.query.product }}</template><template v-if="route.query.category"> · 分类 {{ route.query.category }}</template>
  </p>
  <UiPanel flush>
    <LoadState :loading="loading" :error="error" :empty="!data.length" title="没有符合条件的异常单" message="可调整筛选条件，或提交一张新异常单。" @retry="load">
      <TicketTable :rows="data.slice(0, pageSize)" />
    </LoadState>
    <div v-if="!loading && !error && (page > 1 || data.length > pageSize)" class="pager" aria-label="分页">
      <span class="num">第 {{ page }} 页</span>
      <div class="action-row">
        <UiButton v-if="page > 1" size="sm" :to="{ query: { ...route.query, page: page - 1 } }">上一页</UiButton>
        <UiButton v-if="data.length > pageSize" size="sm" :to="{ query: { ...route.query, page: page + 1 } }">下一页</UiButton>
      </div>
    </div>
  </UiPanel>

  <UiDrawer v-if="exportDrawer" title="批量异步图文导出（Excel）" @close="exportDrawer = false">
    <div class="form-stack">
      <p class="muted" style="font-size: 12px; margin: 0;">
        按当前列表筛选条件在后台队列异步生成 Excel（含工单总表与嵌入图片附件，单次上限 50 张工单 / 100 张图片，文件保留 24 小时）。
      </p>
      <div class="action-row">
        <UiButton variant="primary" :loading="exportBusy" @click="submitBatchExport">按当前筛选提交导出</UiButton>
        <UiButton variant="ghost" @click="loadExports">刷新状态</UiButton>
      </div>
      <p v-if="exportNotice" class="notice ok">{{ exportNotice }}</p>
      <p v-if="exportError" class="notice danger">{{ exportError }}</p>

      <div v-if="!exportJobs.length" class="muted" style="font-size: 12px; padding: 12px 0;">暂无历史导出任务</div>
      <div v-else class="form-stack">
        <div v-for="job in exportJobs" :key="job.id" class="subcard">
          <div class="kv-row" style="padding: 0; border: 0; margin-bottom: 4px;">
            <strong class="mono">任务 #{{ job.id }}</strong>
            <UiTag :tone="(jobStatusMap[job.status] || jobStatusMap.PENDING).tone">
              {{ (jobStatusMap[job.status] || jobStatusMap.PENDING).label }}
            </UiTag>
          </div>
          <div class="muted num" style="font-size: 12px;">
            工单 {{ job.ticket_count }} 条 · 嵌图 {{ job.image_count }} 张 · {{ formatDate(job.created_at, true) }}
          </div>
          <p v-if="job.error_message" class="notice danger" style="margin-top: 6px; font-size: 12px;">{{ job.error_message }}</p>
          <div v-if="job.status === 'DONE'" style="margin-top: 8px;">
            <a class="button button-secondary button-sm" :href="`/api/quality/exports/${job.id}/download`">下载 {{ job.filename || '导出文件.xlsx' }}</a>
          </div>
        </div>
      </div>
    </div>
  </UiDrawer>
</template>
