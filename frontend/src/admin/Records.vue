<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { errorMessage, post, put, request, scopeLabels } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import StatusBadge from '../shared/StatusBadge.vue'
import { DataTable, FilterBar, PageHeader, UiButton, UiDrawer, UiInput, UiPanel, UiSelect } from '../shared/ui'

const props = defineProps({ type: { type: String, required: true } })
const definitions = {
  users: { title: '用户与账号', singular: '用户', help: '维护账号、所属部门和角色授权。' },
  departments: { title: '组织与部门', singular: '部门', help: '管理部门编码和启用状态。' },
  roles: { title: '角色与数据权限', singular: '角色', help: '配置可执行的操作和业务数据范围。' },
  dictionary: { title: '业务字典', singular: '字典项', help: '维护异常分类、严重度与发生车间。' }
}
const dictionaryKinds = { category: '异常分类', severity: '严重度', workshop: '车间' }
const kind = ref('')
const def = computed(() => definitions[props.type])
const path = computed(() => '/admin/' + props.type)
const { data, loading, error, load } = useLoad([], () => request(path.value, { query: props.type === 'dictionary' ? { kind: kind.value } : undefined }))
const optionLoad = useLoad(null, async () => {
  if (props.type === 'users') {
    const [departments, roles] = await Promise.all([request('/admin/departments'), request('/admin/roles')])
    return { departments, roles }
  }
  if (props.type === 'roles') return { permissions: await request('/admin/permissions') }
  return {}
})
const selected = ref(null)
const panel = ref(false)
const keyword = ref('')
const pending = ref(false)
const formError = ref('')
const success = ref('')
const form = reactive({})
const rows = computed(() => data.value.filter(item => [item.username, item.displayName, item.name, item.code, item.label]
  .some(value => value?.toLowerCase().includes(keyword.value.trim().toLowerCase()))))
const permissionNames = {
  'quality.read': '读取品质异常', 'quality.report.complaint': '提交客诉', 'quality.report.internal': '提交内部异常',
  'quality.process': '品质处理', 'quality.export': '导出品质数据', 'quality.case.publish': '发布知识案例',
  'analytics.read': '查看品质看板', 'docs.read': '查看资料', 'docs.read.all-departments': '跨部门查看资料', 'admin.enter': '进入管理端',
  'admin.identity': '组织与授权', 'admin.dictionary': '管理业务字典', 'admin.import': '导入生产数据',
  'admin.documents': '管理受控资料', 'admin.knowledge': '管理知识库索引', 'admin.audit': '查看操作日志'
}
const departmentName = id => optionLoad.data.value?.departments?.find(item => item.id === id)?.name || '—'
const rolesName = ids => ids?.map(id => optionLoad.data.value?.roles?.find(item => item.id === id)?.name || '#' + id).join('、') || '—'

const columns = computed(() => [
  { key: 'name', label: props.type === 'users' ? '用户' : '名称', minWidth: 200 },
  ...(props.type === 'users' ? [
    { key: 'department', label: '部门', width: 140 },
    { key: 'roles', label: '角色', minWidth: 160 }
  ] : []),
  ...(props.type === 'roles' ? [
    { key: 'scope', label: '数据范围', width: 140 },
    { key: 'permissions', label: '权限', width: 100, align: 'right' }
  ] : []),
  ...(props.type === 'dictionary' ? [{ key: 'kind', label: '类型', width: 120 }] : []),
  ...(props.type !== 'roles' ? [{ key: 'active', label: '状态', width: 96, nowrap: true }] : []),
  { key: 'actions', label: '操作', width: 80, align: 'right', nowrap: true }
])

watch(() => props.type, () => {
  keyword.value = ''
  kind.value = ''
  panel.value = false
  success.value = ''
  load()
  optionLoad.load()
}, { immediate: true })

function open(item) {
  selected.value = item
  for (const key of Object.keys(form)) delete form[key]
  Object.assign(form, {
    username: item?.username ?? '', displayName: item?.displayName ?? '', password: '',
    departmentId: item?.departmentId ?? null, roleIds: [...(item?.roleIds || [])],
    code: item?.code ?? '', name: item?.name ?? '', label: item?.label ?? '',
    kind: item?.kind ?? (kind.value || 'category'), active: item?.active ?? true,
    scope: item?.scope ?? 'OWN', permissions: [...(item?.permissions || [])]
  })
  formError.value = ''
  panel.value = true
}

async function save() {
  const id = selected.value?.id
  const keys = {
    users: ['username', 'displayName', 'password', 'departmentId', 'roleIds', 'active'],
    departments: ['code', 'name', 'active'],
    roles: ['code', 'name', 'scope', 'permissions'],
    dictionary: ['code', 'label', 'kind', 'active']
  }[props.type]
  const payload = Object.fromEntries(keys.map(key => [key, form[key]]))
  if (id && payload.password === '') delete payload.password
  pending.value = true
  formError.value = ''
  try {
    if (id) await put(path.value + '/' + id, payload)
    else await post(path.value, payload)
    panel.value = false
    success.value = def.value.singular + '已保存。'
    await load()
    if (props.type === 'users') await optionLoad.load()
  } catch (failure) { formError.value = errorMessage(failure) }
  finally { pending.value = false }
}
</script>

<template>
  <PageHeader :title="def.title" :description="def.help">
    <UiButton variant="primary" icon="plus" @click="open(null)">新增{{ def.singular }}</UiButton>
  </PageHeader>
  <p v-if="success" class="notice ok" role="status">{{ success }}</p>
  <FilterBar @submit="load">
    <UiInput v-model="keyword" class="filter-grow" label="搜索" icon="search" type="search" placeholder="名称或编码" />
    <UiSelect v-if="type === 'dictionary'" v-model="kind" label="字典类型" :options="dictionaryKinds" placeholder="全部类型" @change="load" />
    <template #actions>
      <UiButton type="submit" icon="refresh">刷新</UiButton>
    </template>
  </FilterBar>
  <UiPanel flush>
    <DataTable :columns="columns" :rows="rows" :loading="loading" :error="error" :empty-title="'暂无' + def.singular" :aria-label="def.title" @retry="load">
      <template #cell-name="{ row }">
        <strong>{{ row.displayName || row.name || row.label }}</strong>
        <div class="muted mono">{{ row.username || row.code }}</div>
      </template>
      <template #cell-department="{ row }">{{ departmentName(row.departmentId) }}</template>
      <template #cell-roles="{ row }">{{ rolesName(row.roleIds) }}</template>
      <template #cell-scope="{ row }">{{ scopeLabels[row.scope] || row.scope }}</template>
      <template #cell-permissions="{ row }"><span class="num">{{ row.permissions?.length || 0 }} 项</span></template>
      <template #cell-kind="{ row }">{{ dictionaryKinds[row.kind] || row.kind }}</template>
      <template #cell-active="{ row }"><StatusBadge :value="row.active" /></template>
      <template #cell-actions="{ row }"><UiButton variant="ghost" size="sm" @click="open(row)">编辑</UiButton></template>
    </DataTable>
  </UiPanel>

  <UiDrawer v-if="panel" :title="(selected ? '编辑' : '新增') + def.singular" @close="!pending && (panel = false)">
    <LoadState :loading="optionLoad.loading.value" :error="optionLoad.error.value" @retry="optionLoad.load">
      <form id="record-form" class="form-stack" @submit.prevent="save">
        <template v-if="type === 'users'">
          <label class="ui-field"><span class="ui-field-label">用户名</span><input v-model.trim="form.username" autocomplete="off" maxlength="64" required /></label>
          <label class="ui-field"><span class="ui-field-label">显示名称</span><input v-model.trim="form.displayName" maxlength="100" required /></label>
          <label class="ui-field"><span class="ui-field-label">{{ selected ? '新密码（留空则保留）' : '初始密码' }}</span><input v-model="form.password" type="password" autocomplete="new-password" minlength="10" maxlength="72" :required="!selected" /></label>
          <label class="ui-field"><span class="ui-field-label">所属部门</span><select v-model="form.departmentId"><option :value="null">未分配</option><option v-for="item in optionLoad.data.value?.departments" :key="item.id" :value="item.id" :disabled="!item.active && item.id !== form.departmentId">{{ item.name }}</option></select></label>
          <fieldset class="field-group"><legend>分配角色</legend><div class="form-grid"><label v-for="item in optionLoad.data.value?.roles" :key="item.id" class="check-label"><input v-model="form.roleIds" type="checkbox" :value="item.id" />{{ item.name }}</label></div></fieldset>
        </template>
        <template v-else>
          <label v-if="type === 'dictionary'" class="ui-field"><span class="ui-field-label">字典类型</span><select v-model="form.kind" required><option v-for="(label, code) in dictionaryKinds" :key="code" :value="code">{{ label }}</option></select></label>
          <label class="ui-field"><span class="ui-field-label">编码</span><input v-model.trim="form.code" maxlength="64" required /></label>
          <label v-if="type === 'dictionary'" class="ui-field"><span class="ui-field-label">显示名称</span><input v-model.trim="form.label" maxlength="100" required /></label>
          <label v-else class="ui-field"><span class="ui-field-label">名称</span><input v-model.trim="form.name" maxlength="100" required /></label>
          <template v-if="type === 'roles'">
            <label class="ui-field"><span class="ui-field-label">数据范围</span><select v-model="form.scope" required><option v-for="(label, code) in scopeLabels" :key="code" :value="code">{{ label }}</option></select></label>
            <fieldset class="field-group"><legend>操作权限</legend><div class="form-grid"><label v-for="item in optionLoad.data.value?.permissions" :key="item" class="check-label"><input v-model="form.permissions" type="checkbox" :value="item" />{{ permissionNames[item] || item }}</label></div></fieldset>
          </template>
        </template>
        <label v-if="type !== 'roles'" class="check-label"><input v-model="form.active" type="checkbox" />启用</label>
        <p v-if="formError" class="notice danger" role="alert">{{ formError }}</p>
      </form>
    </LoadState>
    <template #footer>
      <UiButton :disabled="pending" @click="panel = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="record-form" :loading="pending">{{ pending ? '保存中…' : '保存' }}</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.field-group { min-width: 0; border: 1px solid var(--line); border-radius: var(--radius); padding: 8px 12px 12px; margin: 0; }
.field-group legend { font-size: 12px; font-weight: 600; color: var(--ink-700); padding-inline: 4px; }
</style>
