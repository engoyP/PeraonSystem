<script setup>
import { onMounted, reactive, ref } from 'vue'
import { errorMessage, request, resourceLabels, upload } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import { DataTable, FilterBar, PageHeader, UiButton, UiInput, UiPanel, UiSelect } from '../shared/ui'

const filters = reactive({ type: '', search: '' })
const { data, loading, error, load } = useLoad([], () => request('/admin/masterdata', { query: filters }))
const fileInput = ref(null)
const busy = ref(false)
const importError = ref('')
const report = ref(null)
const csv = 'source,type,externalId,code,name,productExternalId,orderExternalId,workOrderExternalId\r\n'
const template = 'data:text/csv;charset=utf-8,' + encodeURIComponent(csv)
const columns = [
  { key: 'name', label: '记录', minWidth: 200 },
  { key: 'type', label: '类型', width: 100, nowrap: true },
  { key: 'source', label: '来源系统', width: 120 },
  { key: 'externalId', label: '外部 ID', width: 140 },
  { key: 'links', label: '关联', width: 140 }
]
onMounted(load)

async function submit() {
  const file = fileInput.value?.files[0]
  if (!file) return
  busy.value = true
  importError.value = ''
  report.value = null
  try {
    report.value = await upload('/admin/masterdata/import', file)
    fileInput.value.value = ''
    await load()
  } catch (failure) { importError.value = errorMessage(failure) }
  finally { busy.value = false }
}
</script>

<template>
  <PageHeader title="生产数据导入" description="从现有系统导入产品、订单、生产工单和批次。">
    <UiButton icon="download" :href="template" download="生产数据导入模板.csv">下载 CSV 模板</UiButton>
  </PageHeader>
  <UiPanel title="上传 CSV">
    <div class="form-stack">
      <form class="inline-form" @submit.prevent="submit">
        <input ref="fileInput" type="file" accept=".csv,text/csv" required />
        <UiButton variant="primary" type="submit" icon="upload" :loading="busy">{{ busy ? '正在导入…' : '开始导入' }}</UiButton>
      </form>
      <p class="muted" style="font-size: 12px">相同来源、类型和外部 ID 会更新原记录。只有填写了明确的外部 ID 才建立关联。</p>
      <p v-if="importError" class="notice danger" role="alert">{{ importError }}</p>
      <template v-if="report">
        <p class="notice" :class="report.errors?.length ? 'warn' : 'ok'" role="status">新增 {{ report.inserted }} 条，更新 {{ report.updated }} 条，失败 {{ report.errors?.length || 0 }} 条。</p>
        <div v-if="report.errors?.length" class="kv-list">
          <div v-for="(item, index) in report.errors" :key="index" class="kv-row">
            <strong class="num">第 {{ item.row }} 行</strong><span>{{ item.message }}</span>
          </div>
        </div>
      </template>
    </div>
  </UiPanel>
  <FilterBar show-submit @submit="load">
    <UiInput v-model.trim="filters.search" class="filter-grow" label="搜索已导入记录" icon="search" type="search" placeholder="编号、名称或外部 ID" />
    <UiSelect v-model="filters.type" label="类型" :options="resourceLabels" placeholder="全部类型" />
  </FilterBar>
  <UiPanel title="已导入记录" flush>
    <DataTable :columns="columns" :rows="data" :loading="loading" :error="error"
      empty-title="暂无导入记录" empty-description="上传包含生产主数据的 CSV 后，可在此核对导入结果。" aria-label="生产数据记录" @retry="load">
      <template #cell-name="{ row }">
        <strong>{{ row.name || row.code }}</strong>
        <div class="muted mono">{{ row.code }}</div>
      </template>
      <template #cell-type="{ row }">{{ resourceLabels[row.type] }}</template>
      <template #cell-externalId="{ row }"><span class="mono">{{ row.externalId }}</span></template>
      <template #cell-links="{ row }">{{ [row.productId && '产品', row.orderId && '订单', row.workOrderId && '工单'].filter(Boolean).join(' · ') || '—' }}</template>
    </DataTable>
  </UiPanel>
</template>

<style scoped>
.inline-form { display: flex; gap: 8px; align-items: center; }
.inline-form > :first-child { flex: 1; min-width: 0; }
</style>
