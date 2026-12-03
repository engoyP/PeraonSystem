<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { errorMessage, formatDate, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import {
  DataTable, EmptyState, FilterBar, PageHeader, UiButton, UiDrawer,
  UiInput, UiPanel, UiSelect, UiTabs, UiTag
} from '../shared/ui'

const activeTab = ref('collections')
const tabs = [
  { value: 'collections', label: '知识库集合' },
  { value: 'chunks', label: '分段预览' },
  { value: 'search', label: '检索测试' }
]

const notice = ref('')
const errorNotice = ref('')

// --- Tab 1: Collections ---
const collectionsLoad = useLoad([], async () => {
  const res = await request('/ai/kb/collections')
  return Array.isArray(res) ? res : (res?.items || [])
})
const departmentsLoad = useLoad([], async () => {
  const res = await request('/admin/departments').catch(() => [])
  return Array.isArray(res) ? res : (res?.items || [])
})

const departmentOptions = computed(() =>
  departmentsLoad.data.value.map(d => ({ value: String(d.id), label: d.name }))
)
const collectionOptions = computed(() =>
  collectionsLoad.data.value.map(c => ({ value: String(c.id), label: c.name }))
)

const collectionColumns = [
  { key: 'name', label: '集合名称', minWidth: 160 },
  { key: 'code', label: '编码', width: 130, nowrap: true },
  { key: 'scope', label: '可见范围', width: 130, nowrap: true },
  { key: 'documentCount', label: '文档数', width: 88, align: 'right' },
  { key: 'chunkCount', label: '分段数', width: 88, align: 'right' },
  { key: 'updatedAt', label: '更新时间', width: 148, nowrap: true, format: v => formatDate(v, true) },
  { key: 'actions', label: '操作', width: 200, align: 'right', nowrap: true }
]

const colOpen = ref(false)
const colEditing = ref(null)
const colPending = ref(false)
const colError = ref('')
const colForm = reactive({
  name: '',
  code: '',
  description: '',
  sharedAll: true,
  departmentId: ''
})

function openCollectionDrawer(item = null) {
  colEditing.value = item
  colError.value = ''
  Object.assign(colForm, {
    name: item?.name || '',
    code: item?.code || '',
    description: item?.description || '',
    sharedAll: item ? Boolean(item.sharedAll) : true,
    departmentId: item?.departmentId != null ? String(item.departmentId) : ''
  })
  colOpen.value = true
}

async function saveCollection() {
  if (!colForm.name.trim()) {
    colError.value = '请填写知识库集合名称。'
    return
  }
  colPending.value = true
  colError.value = ''
  try {
    const payload = {
      name: colForm.name.trim(),
      code: colForm.code.trim() || null,
      description: colForm.description.trim() || null,
      sharedAll: Boolean(colForm.sharedAll),
      departmentId: !colForm.sharedAll && colForm.departmentId ? Number(colForm.departmentId) : null
    }
    if (colEditing.value?.id) {
      await put(`/ai/kb/collections/${colEditing.value.id}`, payload)
      notice.value = '知识库集合已更新。'
    } else {
      await post('/ai/kb/collections', payload)
      notice.value = '知识库集合已创建。'
    }
    colOpen.value = false
    await collectionsLoad.load()
  } catch (e) {
    colError.value = errorMessage(e)
  } finally {
    colPending.value = false
  }
}

async function deleteCollection(row) {
  if (!window.confirm(`确认删除知识库集合「${row.name}」？`)) return
  errorNotice.value = ''
  try {
    await request(`/ai/kb/collections/${row.id}`, { method: 'DELETE' })
    notice.value = `已删除集合「${row.name}」。`
    await collectionsLoad.load()
  } catch (e) {
    errorNotice.value = errorMessage(e)
  }
}

const rebuildingId = ref(null)
async function rebuildIndex(collectionId = null) {
  rebuildingId.value = collectionId ?? 'ALL'
  notice.value = ''
  errorNotice.value = ''
  try {
    const res = await post('/ai/kb/rebuild', collectionId ? { collectionId } : {})
    notice.value = res?.message || '知识库重建索引任务已提交。'
    await collectionsLoad.load()
  } catch (e) {
    errorNotice.value = errorMessage(e)
  } finally {
    rebuildingId.value = null
  }
}

// --- Tab 2: Chunks ---
const chunkFilters = reactive({ collectionId: '', search: '' })
const chunksLoad = useLoad([], async () => {
  const res = await request('/ai/kb/chunks', { query: chunkFilters })
  return Array.isArray(res) ? res : (res?.items || [])
})

const chunkColumns = [
  { key: 'documentTitle', label: '来源文档', minWidth: 160 },
  { key: 'headingPath', label: '章节路径', minWidth: 150 },
  { key: 'pageNo', label: '页码', width: 72, align: 'right' },
  { key: 'tokenCount', label: '长度', width: 80, align: 'right' },
  { key: 'snippet', label: '分段摘要', minWidth: 240 },
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
]

const inspectedChunk = ref(null)

function resetChunkFilters() {
  chunkFilters.collectionId = ''
  chunkFilters.search = ''
  chunksLoad.load()
}

// --- Tab 3: Search Test ---
const searchForm = reactive({ query: '', collectionId: '', topK: 8 })
const searchPending = ref(false)
const searchError = ref('')
const searchHits = ref([])
const searchDone = ref(false)

async function runSearchTest() {
  if (!searchForm.query.trim()) {
    searchError.value = '请输入测试查询语句。'
    return
  }
  searchPending.value = true
  searchError.value = ''
  try {
    const res = await post('/ai/kb/test-search', {
      query: searchForm.query.trim(),
      collectionId: searchForm.collectionId ? Number(searchForm.collectionId) : null,
      topK: Number(searchForm.topK || 8)
    })
    searchHits.value = Array.isArray(res) ? res : (res?.hits || res?.items || [])
    searchDone.value = true
  } catch (e) {
    searchError.value = errorMessage(e)
  } finally {
    searchPending.value = false
  }
}

watch(activeTab, tab => {
  if (tab === 'chunks' && !chunksLoad.data.value.length) chunksLoad.load()
})

onMounted(() => {
  collectionsLoad.load()
  departmentsLoad.load()
})
</script>

<template>
  <PageHeader title="知识库管理" description="管理知识库集合权限、查看文档分段切分效果并测试语义与关键词检索召回。">
    <template v-if="activeTab === 'collections'">
      <UiButton variant="secondary" :loading="rebuildingId === 'ALL'" @click="rebuildIndex()">全量重建索引</UiButton>
      <UiButton variant="primary" icon="plus" @click="openCollectionDrawer()">新建集合</UiButton>
    </template>
    <UiButton v-else-if="activeTab === 'chunks'" variant="secondary" @click="chunksLoad.load">刷新分段</UiButton>
  </PageHeader>

  <UiTabs v-model="activeTab" :tabs="tabs" />
  <p v-if="notice" class="notice ok" role="status">{{ notice }}</p>
  <p v-if="errorNotice" class="notice danger" role="alert">{{ errorNotice }}</p>

  <!-- TAB 1: Collections -->
  <div v-if="activeTab === 'collections'" class="page-stack">
    <UiPanel flush>
      <DataTable
        :columns="collectionColumns"
        :rows="collectionsLoad.data.value"
        :loading="collectionsLoad.loading.value"
        :error="collectionsLoad.error.value"
        empty-title="暂无知识库集合"
        empty-description="点击右上角「新建集合」创建受控资料或案例知识库。"
        @retry="collectionsLoad.load"
      >
        <template #cell-code="{ value }"><span class="mono">{{ value || '—' }}</span></template>
        <template #cell-scope="{ row }">
          <UiTag :tone="row.sharedAll ? 'blue' : 'amber'">
            {{ row.sharedAll ? '全厂共享' : (row.departmentName || ('部门 #' + row.departmentId)) }}
          </UiTag>
        </template>
        <template #cell-documentCount="{ value }"><span class="num">{{ value ?? 0 }}</span></template>
        <template #cell-chunkCount="{ value }"><span class="num">{{ value ?? 0 }}</span></template>
        <template #cell-actions="{ row }">
          <div class="action-row" style="justify-content: flex-end">
            <UiButton variant="ghost" size="sm" :loading="rebuildingId === row.id" @click="rebuildIndex(row.id)">重建索引</UiButton>
            <UiButton variant="ghost" size="sm" @click="openCollectionDrawer(row)">编辑</UiButton>
            <UiButton variant="ghost" size="sm" @click="deleteCollection(row)">删除</UiButton>
          </div>
        </template>
      </DataTable>
    </UiPanel>
  </div>

  <!-- TAB 2: Chunks -->
  <div v-else-if="activeTab === 'chunks'" class="page-stack">
    <FilterBar show-submit show-reset @submit="chunksLoad.load" @reset="resetChunkFilters">
      <UiSelect v-model="chunkFilters.collectionId" label="知识库集合" :options="collectionOptions" placeholder="全部集合" />
      <UiInput v-model.trim="chunkFilters.search" class="filter-grow" label="关键词" icon="search" placeholder="搜索标题、章节路径或分段正文" />
    </FilterBar>

    <UiPanel flush>
      <DataTable
        :columns="chunkColumns"
        :rows="chunksLoad.data.value"
        :loading="chunksLoad.loading.value"
        :error="chunksLoad.error.value"
        clickable
        empty-title="暂无分段数据"
        empty-description="请先在知识库集合中执行重建索引，或调整筛选条件。"
        @row-click="row => inspectedChunk = row"
        @retry="chunksLoad.load"
      >
        <template #cell-documentTitle="{ row }">{{ row.documentTitle || row.title || row.sourceTitle || '—' }}</template>
        <template #cell-headingPath="{ value }"><span class="muted">{{ value || '—' }}</span></template>
        <template #cell-pageNo="{ value }"><span class="num">{{ value ?? '—' }}</span></template>
        <template #cell-tokenCount="{ row }"><span class="num">{{ row.tokenCount ?? row.content?.length ?? '—' }}</span></template>
        <template #cell-snippet="{ row }">
          <span class="chunk-preview">{{ (row.content || row.snippet || '').slice(0, 90) }}</span>
        </template>
        <template #cell-actions="{ row }">
          <UiButton variant="ghost" size="sm" @click.stop="inspectedChunk = row">查看</UiButton>
        </template>
      </DataTable>
    </UiPanel>
  </div>

  <!-- TAB 3: Search Test -->
  <div v-else class="page-stack">
    <UiPanel title="检索召回测试" subtitle="输入业务问题，验证知识库分段匹配分数与上下文片段。">
      <form class="form-stack" @submit.prevent="runSearchTest">
        <p v-if="searchError" class="notice danger">{{ searchError }}</p>
        <div class="search-row">
          <UiInput v-model.trim="searchForm.query" class="filter-grow" label="查询语句 *" placeholder="例如：泵头尺寸超差检验标准是什么？" required />
          <UiSelect v-model="searchForm.collectionId" label="限定集合" :options="collectionOptions" placeholder="全部集合" />
          <UiInput v-model="searchForm.topK" label="返回条数" type="number" min="1" max="20" style="width: 96px" />
          <UiButton variant="primary" type="submit" icon="search" :loading="searchPending" style="align-self: flex-end">测试检索</UiButton>
        </div>
      </form>
    </UiPanel>

    <UiPanel title="命中结果">
      <template #actions>
        <span v-if="searchDone" class="muted num" style="font-size: 12px">共 {{ searchHits.length }} 条命中</span>
      </template>
      <div v-if="searchHits.length" class="hit-list">
        <article v-for="(hit, idx) in searchHits" :key="hit.chunkId || idx" class="hit-card">
          <div class="hit-head">
            <div class="hit-title">
              <span class="hit-rank num">#{{ idx + 1 }}</span>
              <strong>{{ hit.title || hit.documentTitle || hit.source || '未命名文档' }}</strong>
              <span v-if="hit.heading || hit.headingPath" class="muted">· {{ hit.heading || hit.headingPath }}</span>
              <span v-if="hit.pageNo || hit.page" class="muted num">· 第 {{ hit.pageNo || hit.page }} 页</span>
            </div>
            <UiTag tone="blue" class="num">得分 {{ hit.score != null ? Number(hit.score).toFixed(3) : '—' }}</UiTag>
          </div>
          <p class="hit-snippet">{{ hit.snippet || hit.content || '—' }}</p>
        </article>
      </div>
      <EmptyState
        v-else
        icon="search"
        :title="searchDone ? '未检索到匹配分段' : '尚未执行检索测试'"
        :description="searchDone ? '可尝试更换关键词或检查知识库索引状态。' : '在上方输入查询语句并点击「测试检索」。'"
      />
    </UiPanel>
  </div>

  <!-- Collection Drawer -->
  <UiDrawer v-if="colOpen" :title="colEditing ? '编辑知识库集合' : '新建知识库集合'" @close="colOpen = false">
    <form id="kb-col-form" class="form-stack" @submit.prevent="saveCollection">
      <p v-if="colError" class="notice danger">{{ colError }}</p>
      <UiInput v-model.trim="colForm.name" label="集合名称 *" required placeholder="如 品质检验标准库" />
      <UiInput v-model.trim="colForm.code" label="集合编码" placeholder="如 KB-QUALITY-STD" />
      <UiInput v-model.trim="colForm.description" label="描述" type="textarea" rows="3" placeholder="说明该集合收录的资料范围" />
      <label class="check-label"><input v-model="colForm.sharedAll" type="checkbox" /> 全厂共享可见</label>
      <UiSelect
        v-if="!colForm.sharedAll"
        v-model="colForm.departmentId"
        label="归属部门"
        :options="departmentOptions"
        placeholder="选择可见部门"
      />
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="colOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="kb-col-form" :loading="colPending">保存</UiButton>
    </template>
  </UiDrawer>

  <!-- Chunk Inspection Drawer -->
  <UiDrawer
    v-if="inspectedChunk"
    wide
    :title="inspectedChunk.documentTitle || inspectedChunk.title || '分段详情'"
    :subtitle="[inspectedChunk.headingPath, inspectedChunk.pageNo ? `第 ${inspectedChunk.pageNo} 页` : ''].filter(Boolean).join(' · ')"
    @close="inspectedChunk = null"
  >
    <div class="form-stack">
      <dl class="detail-grid">
        <div class="detail-item"><dt>章节路径</dt><dd>{{ inspectedChunk.headingPath || '—' }}</dd></div>
        <div class="detail-item"><dt>页码</dt><dd class="num">{{ inspectedChunk.pageNo ?? '—' }}</dd></div>
        <div class="detail-item"><dt>分段序号</dt><dd class="num">{{ inspectedChunk.chunkIndex ?? inspectedChunk.id ?? '—' }}</dd></div>
        <div class="detail-item"><dt>字符/Token 数</dt><dd class="num">{{ inspectedChunk.tokenCount ?? inspectedChunk.content?.length ?? '—' }}</dd></div>
      </dl>
      <div>
        <h3 class="subhead">分段全文</h3>
        <pre class="chunk-full">{{ inspectedChunk.content || inspectedChunk.snippet || '—' }}</pre>
      </div>
    </div>
  </UiDrawer>
</template>

<style scoped>
.page-stack { display: flex; flex-direction: column; gap: 14px; }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.search-row { display: flex; gap: 10px; flex-wrap: wrap; align-items: flex-end; }
.check-label { display: inline-flex; align-items: center; gap: 8px; font-size: 13px; color: var(--ink-700); }
.chunk-preview { display: block; font-size: 12px; color: var(--ink-700); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 360px; }
.chunk-full {
  margin: 0;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--bg);
  font-family: inherit;
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}
.subhead { font-size: 12px; font-weight: 600; color: var(--ink-600); margin-bottom: 6px; }
.hit-list { display: flex; flex-direction: column; gap: 10px; }
.hit-card { padding: 12px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--surface); display: flex; flex-direction: column; gap: 6px; }
.hit-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.hit-title { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 13px; color: var(--ink-900); }
.hit-rank { font-weight: 600; color: var(--brand); }
.hit-snippet { margin: 0; font-size: 13px; line-height: 1.55; color: var(--ink-700); white-space: pre-wrap; }
</style>
