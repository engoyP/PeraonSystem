<script setup>
import { computed, onMounted, ref } from 'vue'
import { formatDate, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import StatusBadge from '../shared/StatusBadge.vue'
import { DataTable, FilterBar, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiSelect, UiTag } from '../shared/ui'

const keyword = ref('')
const category = ref('')
const selected = ref(null)
const { data, loading, error, load } = useLoad([], () => request('/documents'))
const history = useLoad([], () => request('/documents/' + selected.value.id + '/versions'))
const categories = computed(() => [...new Set(data.value.map(doc => doc.category))])
const documents = computed(() => data.value.filter(doc => (!category.value || doc.category === category.value)
  && [doc.title, doc.code, doc.filename].some(value => value?.toLowerCase().includes(keyword.value.trim().toLowerCase()))))
const columns = [
  { key: 'title', label: '资料', minWidth: 220 },
  { key: 'category', label: '类型', width: 120, nowrap: true },
  { key: 'version', label: '当前版本', width: 90, align: 'right', nowrap: true },
  { key: 'publishedAt', label: '发布时间', width: 120, align: 'right', nowrap: true, sortable: true },
  { key: 'actions', label: '操作', width: 160, align: 'right', nowrap: true }
]
function showHistory(doc) {
  selected.value = doc
  history.load()
}
onMounted(load)
</script>

<template>
  <PageHeader title="资料中心" description="查阅当前生效的作业指导书、检验标准和图纸。" />
  <FilterBar>
    <UiInput v-model="keyword" class="filter-grow" label="搜索资料" icon="search" type="search" placeholder="资料名称或编号" />
    <UiSelect v-model="category" label="资料类型" :options="categories" placeholder="全部类型" />
  </FilterBar>
  <UiPanel flush>
    <DataTable :columns="columns" :rows="documents" :loading="loading" :error="error"
      empty-title="暂无可查阅的资料" empty-description="有权限的已发布资料将出现在这里。" aria-label="生效资料" @retry="load">
      <template #cell-title="{ row }">
        <a :href="'/api/document-versions/' + row.versionId + '/download'" style="font-weight: 500">{{ row.title }}</a>
        <div class="muted mono">{{ row.code }}</div>
      </template>
      <template #cell-category="{ row }"><UiTag>{{ row.category }}</UiTag></template>
      <template #cell-version="{ row }"><span class="num">V{{ row.version }}</span></template>
      <template #cell-publishedAt="{ row }">{{ formatDate(row.publishedAt) }}</template>
      <template #cell-actions="{ row }">
        <div class="action-row" style="justify-content: flex-end">
          <UiButton size="sm" icon="download" :href="'/api/document-versions/' + row.versionId + '/download'">下载</UiButton>
          <UiButton variant="ghost" size="sm" @click="showHistory(row)">版本记录</UiButton>
        </div>
      </template>
    </DataTable>
  </UiPanel>
  <UiDrawer v-if="selected" :title="selected.title + ' · 版本记录'" @close="selected = null">
    <LoadState :loading="history.loading.value" :error="history.error.value" :empty="!history.data.value.length" title="暂无可见版本" @retry="history.load">
      <div class="kv-list">
        <div v-for="item in history.data.value" :key="item.id" class="kv-row">
          <div>
            <strong class="num">V{{ item.version }}</strong>
            <div class="muted" style="font-size: 12px">{{ item.filename }} · {{ formatDate(item.publishedAt) }}</div>
          </div>
          <div class="action-row">
            <StatusBadge :value="item.state" />
            <UiButton size="sm" :href="'/api/document-versions/' + item.id + '/download'">下载</UiButton>
          </div>
        </div>
      </div>
    </LoadState>
  </UiDrawer>
</template>
