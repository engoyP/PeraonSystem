<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { errorMessage, formatDate, post, put, request, upload } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import StatusBadge from '../shared/StatusBadge.vue'
import { DataTable, FilterBar, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiTag } from '../shared/ui'

const panel = ref('')
const selected = ref(null)
const form = reactive({ code: '', title: '', category: 'SOP', departmentId: null })
const departmentId = ref(null)
const file = ref(null)
const busy = ref(false)
const errorAction = ref('')
const success = ref('')
const keyword = ref('')
const { data, loading, error, load } = useLoad([], () => request('/admin/documents'))
const versions = useLoad([], () => request('/admin/documents/' + selected.value.id + '/versions'))
const departments = useLoad([], () => request('/admin/document-departments'))
const rows = computed(() => data.value.filter(item => [item.code, item.title, item.category].some(value => value?.toLowerCase().includes(keyword.value.trim().toLowerCase()))))
const scopeName = id => id == null ? '全厂共享' : departments.data.value.find(item => item.id === id)?.name || '部门 #' + id
const columns = [
  { key: 'title', label: '资料', minWidth: 220 },
  { key: 'category', label: '类型', width: 110, nowrap: true },
  { key: 'scope', label: '可见范围', width: 130 },
  { key: 'version', label: '当前版本', width: 100, align: 'right', nowrap: true },
  { key: 'actions', label: '操作', width: 100, align: 'right', nowrap: true }
]
onMounted(() => { load(); departments.load() })

function create() {
  Object.assign(form, { code: '', title: '', category: 'SOP', departmentId: null })
  errorAction.value = ''
  success.value = ''
  panel.value = 'create'
}

function open(item) {
  selected.value = item
  departmentId.value = item.departmentId
  errorAction.value = ''
  panel.value = 'versions'
  versions.load()
}

function close() {
  if (!busy.value) panel.value = ''
}

async function act(operation, message, reloadVersions = false) {
  busy.value = true
  errorAction.value = ''
  try {
    await operation()
    success.value = message
    await load()
    if (reloadVersions) {
      const current = data.value.find(item => item.id === selected.value.id)
      if (current) selected.value = current
      await versions.load()
    }
  } catch (failure) { errorAction.value = errorMessage(failure) }
  finally { busy.value = false }
}

function save() {
  return act(async () => {
    const record = await post('/admin/documents', { ...form })
    open({ ...form, id: record.id })
  }, '资料已创建，可上传第一个版本。')
}

function uploadVersion() {
  const chosen = file.value?.files[0]
  if (!chosen) return
  return act(async () => {
    await upload('/admin/documents/' + selected.value.id + '/versions', chosen)
    file.value.value = ''
  }, '草稿版本已上传。', true)
}

function changeState(version, action) {
  return act(() => post('/admin/document-versions/' + version.id + '/' + action),
    action === 'publish' ? '资料版本已发布。' : '资料版本已撤回。', true)
}
</script>

<template>
  <PageHeader title="受控资料发布" description="上传版本、设置可见部门并发布生效资料。">
    <UiButton variant="primary" icon="plus" @click="create">新增资料</UiButton>
  </PageHeader>
  <p v-if="success && !panel" class="notice ok" role="status">{{ success }}</p>
  <FilterBar @submit="load">
    <UiInput v-model="keyword" class="filter-grow" label="搜索资料" icon="search" type="search" placeholder="资料编号、名称或类型" />
    <template #actions>
      <UiButton type="submit" icon="refresh">刷新</UiButton>
    </template>
  </FilterBar>
  <UiPanel flush>
    <DataTable :columns="columns" :rows="rows" :loading="loading" :error="error"
      empty-title="暂无受控资料" empty-description="新增资料后可上传草稿并发布版本。" aria-label="受控资料" @retry="load">
      <template #cell-title="{ row }">
        <strong>{{ row.title }}</strong>
        <div class="muted mono">{{ row.code }}</div>
      </template>
      <template #cell-category="{ row }"><UiTag>{{ row.category }}</UiTag></template>
      <template #cell-scope="{ row }">{{ scopeName(row.departmentId) }}</template>
      <template #cell-version="{ row }"><span class="num">{{ row.version == null ? '尚未发布' : 'V' + row.version }}</span></template>
      <template #cell-actions="{ row }"><UiButton variant="ghost" size="sm" @click="open(row)">管理版本</UiButton></template>
    </DataTable>
  </UiPanel>

  <UiDrawer v-if="panel" :title="panel === 'create' ? '新增受控资料' : selected.title + ' · 版本管理'" wide @close="close">
    <div class="form-stack">
      <p v-if="errorAction" class="notice danger" role="alert">{{ errorAction }}</p>
      <p v-if="success" class="notice ok" role="status">{{ success }}</p>
      <p v-if="departments.error.value" class="notice warn">{{ departments.error.value }} <UiButton variant="ghost" size="sm" @click="departments.load">重试</UiButton></p>
      <form v-if="panel === 'create'" id="create-doc-form" class="form-stack" @submit.prevent="save">
        <label class="ui-field"><span class="ui-field-label">资料编号</span><input v-model.trim="form.code" maxlength="80" required /></label>
        <label class="ui-field"><span class="ui-field-label">资料名称</span><input v-model.trim="form.title" maxlength="200" required /></label>
        <label class="ui-field"><span class="ui-field-label">资料类型</span><select v-model="form.category"><option>SOP</option><option>检验标准</option><option>图纸</option><option>其他</option></select></label>
        <label class="ui-field"><span class="ui-field-label">可见范围</span><select v-model="form.departmentId"><option :value="null">全厂共享</option><option v-for="item in departments.data.value" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
      </form>
      <template v-else>
        <form class="inline-form" @submit.prevent="act(() => put('/admin/documents/' + selected.id + '/scope', { departmentId }), '可见范围已保存。', true)">
          <label class="ui-field" style="flex: 1"><span class="ui-field-label">可见范围</span><select v-model="departmentId"><option :value="null">全厂共享</option><option v-for="item in departments.data.value" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
          <UiButton type="submit" :disabled="busy || departmentId === selected.departmentId" style="align-self: flex-end">保存范围</UiButton>
        </form>
        <form class="inline-form" @submit.prevent="uploadVersion">
          <label class="ui-field" style="flex: 1"><span class="ui-field-label">上传草稿版本</span><input ref="file" type="file" required /></label>
          <UiButton variant="primary" type="submit" icon="upload" :loading="busy" style="align-self: flex-end">上传</UiButton>
        </form>
        <LoadState :loading="versions.loading.value" :error="versions.error.value" :empty="!versions.data.value.length" title="暂无版本" compact @retry="versions.load">
          <div class="kv-list">
            <div v-for="item in versions.data.value" :key="item.id" class="kv-row">
              <div>
                <strong class="num">V{{ item.version }}</strong>
                <div class="muted" style="font-size: 12px">{{ item.filename }} · {{ formatDate(item.publishedAt || item.createdAt) }}</div>
                <div class="action-row" style="margin-top: 4px"><StatusBadge :value="item.state" /><StatusBadge v-if="item.indexState" :value="item.indexState" /></div>
              </div>
              <div class="action-row">
                <UiButton size="sm" :href="'/api/admin/document-versions/' + item.id + '/download'">下载</UiButton>
                <UiButton v-if="item.state === 'DRAFT'" variant="primary" size="sm" :disabled="busy" @click="changeState(item, 'publish')">发布</UiButton>
                <UiButton v-if="item.state === 'PUBLISHED'" variant="danger" size="sm" :disabled="busy" @click="changeState(item, 'withdraw')">撤回</UiButton>
              </div>
            </div>
          </div>
        </LoadState>
      </template>
    </div>
    <template v-if="panel === 'create'" #footer>
      <UiButton :disabled="busy" @click="close">取消</UiButton>
      <UiButton variant="primary" type="submit" form="create-doc-form" :loading="busy">创建资料</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.inline-form { display: flex; gap: 8px; align-items: center; }
</style>
