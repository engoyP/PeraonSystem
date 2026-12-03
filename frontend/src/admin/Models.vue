<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { errorMessage, formatDate, post, put, request } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import {
  DataTable, FilterBar, PageHeader, UiButton, UiChart, UiDrawer,
  UiInput, UiPanel, UiSelect, UiStat, UiTabs, UiTag
} from '../shared/ui'

const activeTab = ref('providers')
const tabs = [
  { value: 'providers', label: '供应商与模型' },
  { value: 'routes', label: '场景路由' },
  { value: 'usage', label: '用量统计' },
  { value: 'logs', label: '调用日志' }
]

const adapterMap = {
  OPENAI_API: { label: 'API', tone: 'blue' },
  API: { label: 'API', tone: 'blue' },
  MCP: { label: 'MCP', tone: 'amber' },
  CLI: { label: 'CLI', tone: 'green' }
}
const adapterOptions = [
  { value: 'OPENAI_API', label: 'API 接口' },
  { value: 'MCP', label: 'MCP 协议服务' },
  { value: 'CLI', label: 'CLI 本地命令' }
]
const modelTypeOptions = [
  { value: 'chat', label: '对话模型 (chat)' },
  { value: 'embedding', label: '向量模型 (embedding)' }
]
const sceneList = [
  { code: 'qa', label: '知识问答', desc: '基于受控文档与案例库的检索增强问答' },
  { code: 'agent', label: '业务智能体', desc: '具备工具调用能力的生产与品质业务分析' },
  { code: 'report', label: '报告生成', desc: '生产日报、品质周报与 8D 报告草稿生成' },
  { code: 'embedding', label: '向量检索', desc: '知识库文档分段向量化与语义检索' }
]
const sceneLabelMap = Object.fromEntries(sceneList.map(s => [s.code, s.label]))

const notice = ref('')
const errorNotice = ref('')

// --- Tab 1: Providers & Models ---
const presetsLoad = useLoad([], async () => {
  const res = await request('/ai/provider-presets')
  return Array.isArray(res) ? res : (res?.items || [])
})
const providersLoad = useLoad([], async () => {
  const res = await request('/ai/providers')
  return Array.isArray(res) ? res : (res?.items || [])
})
const modelsLoad = useLoad([], async () => {
  const res = await request('/ai/models')
  return Array.isArray(res) ? res : (res?.items || [])
})

const providerColumns = [
  { key: 'name', label: '供应商名称', minWidth: 150 },
  { key: 'adapterType', label: '接入方式', width: 96, nowrap: true },
  { key: 'endpoint', label: '端点 / 命令', minWidth: 200 },
  { key: 'maskedApiKey', label: 'API Key', width: 140, nowrap: true },
  { key: 'dailyTokenLimit', label: '日 Token 上限', width: 120, align: 'right' },
  { key: 'enabled', label: '状态', width: 88, nowrap: true },
  { key: 'actions', label: '操作', width: 200, align: 'right', nowrap: true }
]

const modelColumns = [
  { key: 'modelName', label: '模型标识', minWidth: 160 },
  { key: 'providerName', label: '所属供应商', width: 140 },
  { key: 'modelType', label: '类型', width: 100, nowrap: true },
  { key: 'contextLength', label: '上下文长度', width: 110, align: 'right' },
  { key: 'price', label: '价格 (输入/输出 /1k)', width: 160, align: 'right', nowrap: true },
  { key: 'enabled', label: '状态', width: 88, nowrap: true },
  { key: 'actions', label: '操作', width: 120, align: 'right', nowrap: true }
]

const providerNameMap = computed(() => {
  const map = {}
  for (const p of providersLoad.data.value) map[p.id] = p.name
  return map
})

const providerOptions = computed(() =>
  providersLoad.data.value.map(p => ({ value: String(p.id), label: `${p.name} (${p.adapterType || 'API'})` }))
)

// Provider drawer
const providerOpen = ref(false)
const providerEditing = ref(null)
const providerPending = ref(false)
const providerError = ref('')
const activePreset = ref(null)
const quickAddProvider = ref(null)
const quickAddingModel = ref('')

const providerForm = reactive({
  name: '',
  presetCode: '',
  adapterType: 'OPENAI_API',
  baseUrl: '',
  mcpEndpoint: '',
  cliCommand: '',
  apiKey: '',
  dailyTokenLimit: '',
  enabled: true
})

function openProviderDrawer(item = null, preset = null) {
  providerEditing.value = item
  activePreset.value = preset
  providerError.value = ''
  if (item) {
    Object.assign(providerForm, {
      name: item.name || '',
      presetCode: item.presetCode || '',
      adapterType: item.adapterType || 'OPENAI_API',
      baseUrl: item.baseUrl || '',
      mcpEndpoint: item.mcpEndpoint || '',
      cliCommand: item.cliCommand || '',
      apiKey: '',
      dailyTokenLimit: item.dailyTokenLimit ?? '',
      enabled: item.enabled ?? true
    })
  } else if (preset) {
    Object.assign(providerForm, {
      name: preset.name || '',
      presetCode: preset.code || preset.presetCode || '',
      adapterType: preset.adapterType || 'OPENAI_API',
      baseUrl: preset.baseUrl || '',
      mcpEndpoint: preset.mcpEndpoint || '',
      cliCommand: preset.cliCommand || '',
      apiKey: '',
      dailyTokenLimit: preset.dailyTokenLimit ?? '',
      enabled: true
    })
  } else {
    Object.assign(providerForm, {
      name: '', presetCode: 'custom', adapterType: 'OPENAI_API',
      baseUrl: '', mcpEndpoint: '', cliCommand: '', apiKey: '', dailyTokenLimit: '', enabled: true
    })
  }
  providerOpen.value = true
}

async function saveProvider() {
  if (!providerForm.name.trim()) {
    providerError.value = '请填写供应商名称。'
    return
  }
  providerPending.value = true
  providerError.value = ''
  try {
    const payload = {
      name: providerForm.name.trim(),
      presetCode: providerForm.presetCode || null,
      adapterType: providerForm.adapterType,
      baseUrl: providerForm.baseUrl.trim() || null,
      mcpEndpoint: providerForm.mcpEndpoint.trim() || null,
      cliCommand: providerForm.cliCommand.trim() || null,
      dailyTokenLimit: providerForm.dailyTokenLimit !== '' && providerForm.dailyTokenLimit !== null
        ? Number(providerForm.dailyTokenLimit) : null,
      enabled: Boolean(providerForm.enabled)
    }
    if (providerForm.apiKey.trim()) payload.apiKey = providerForm.apiKey.trim()

    let saved
    if (providerEditing.value?.id) {
      saved = await put(`/ai/providers/${providerEditing.value.id}`, payload)
      notice.value = '供应商配置已更新。'
    } else {
      saved = await post('/ai/providers', payload)
      notice.value = '供应商已新增。'
      if (activePreset.value?.suggestedModels?.length && saved?.id) {
        quickAddProvider.value = {
          id: saved.id,
          name: saved.name || payload.name,
          models: activePreset.value.suggestedModels
        }
      }
    }
    providerOpen.value = false
    await providersLoad.load()
  } catch (e) {
    providerError.value = errorMessage(e)
  } finally {
    providerPending.value = false
  }
}

async function oneClickAddModel(suggested) {
  if (!quickAddProvider.value?.id) return
  const modelName = typeof suggested === 'string' ? suggested : suggested.modelName
  const modelType = typeof suggested === 'string' ? (modelName.includes('embed') ? 'embedding' : 'chat') : (suggested.modelType || 'chat')
  quickAddingModel.value = modelName
  errorNotice.value = ''
  try {
    await post('/ai/models', {
      providerId: quickAddProvider.value.id,
      modelName,
      modelType,
      contextLength: suggested.contextLength || 32768,
      inputPricePer1k: suggested.inputPricePer1k ?? 0,
      outputPricePer1k: suggested.outputPricePer1k ?? 0,
      enabled: true
    })
    notice.value = `已快速添加模型 ${modelName}。`
    await modelsLoad.load()
  } catch (e) {
    errorNotice.value = errorMessage(e)
  } finally {
    quickAddingModel.value = ''
  }
}

const testingId = ref(null)
async function testProvider(row) {
  testingId.value = row.id
  notice.value = ''
  errorNotice.value = ''
  try {
    const res = await post(`/ai/providers/${row.id}/test`, {})
    if (res?.ok === false) {
      errorNotice.value = `连接测试失败（${row.name}）：${res.message || '请检查端点与凭据'}`
    } else {
      const latency = res?.latencyMs != null ? `，耗时 ${res.latencyMs} ms` : ''
      const fetched = Array.isArray(res?.models) ? res.models : []
      if (fetched.length) {
        quickAddProvider.value = {
          id: row.id,
          name: row.name,
          models: fetched
        }
        notice.value = `连接测试通过（${row.name}）${latency}，获取到 ${fetched.length} 个可用模型，可在下方快捷添加。`
      } else {
        notice.value = `连接测试通过（${row.name}）${latency}。`
      }
    }
  } catch (e) {
    errorNotice.value = `连接测试失败（${row.name}）：${errorMessage(e)}`
  } finally {
    testingId.value = null
  }
}

async function deleteProvider(row) {
  if (!window.confirm(`确认删除供应商「${row.name}」及其关联配置？`)) return
  errorNotice.value = ''
  try {
    await request(`/ai/providers/${row.id}`, { method: 'DELETE' })
    notice.value = `已删除供应商「${row.name}」。`
    await Promise.all([providersLoad.load(), modelsLoad.load()])
  } catch (e) {
    errorNotice.value = errorMessage(e)
  }
}

// Model drawer
const modelOpen = ref(false)
const modelEditing = ref(null)
const modelPending = ref(false)
const modelError = ref('')
const modelForm = reactive({
  providerId: '',
  modelName: '',
  modelType: 'chat',
  contextLength: 32768,
  inputPricePer1k: 0,
  outputPricePer1k: 0,
  enabled: true
})

function openModelDrawer(item = null) {
  modelEditing.value = item
  modelError.value = ''
  Object.assign(modelForm, {
    providerId: item?.providerId != null ? String(item.providerId) : (providerOptions.value[0]?.value || ''),
    modelName: item?.modelName || '',
    modelType: item?.modelType || 'chat',
    contextLength: item?.contextLength ?? 32768,
    inputPricePer1k: item?.inputPricePer1k ?? 0,
    outputPricePer1k: item?.outputPricePer1k ?? 0,
    enabled: item?.enabled ?? true
  })
  modelOpen.value = true
}

async function saveModel() {
  if (!modelForm.providerId || !modelForm.modelName.trim()) {
    modelError.value = '请选择供应商并填写模型标识。'
    return
  }
  modelPending.value = true
  modelError.value = ''
  try {
    const payload = {
      providerId: Number(modelForm.providerId),
      modelName: modelForm.modelName.trim(),
      modelType: modelForm.modelType,
      contextLength: Number(modelForm.contextLength || 32768),
      inputPricePer1k: Number(modelForm.inputPricePer1k || 0),
      outputPricePer1k: Number(modelForm.outputPricePer1k || 0),
      enabled: Boolean(modelForm.enabled)
    }
    if (modelEditing.value?.id) {
      await put(`/ai/models/${modelEditing.value.id}`, payload)
      notice.value = '模型配置已更新。'
    } else {
      await post('/ai/models', payload)
      notice.value = '模型已新增。'
    }
    modelOpen.value = false
    await modelsLoad.load()
  } catch (e) {
    modelError.value = errorMessage(e)
  } finally {
    modelPending.value = false
  }
}

async function deleteModel(row) {
  if (!window.confirm(`确认删除模型「${row.modelName}」？`)) return
  errorNotice.value = ''
  try {
    await request(`/ai/models/${row.id}`, { method: 'DELETE' })
    notice.value = `已删除模型「${row.modelName}」。`
    await modelsLoad.load()
  } catch (e) {
    errorNotice.value = errorMessage(e)
  }
}

// --- Tab 2: Scene Routes ---
const routesState = reactive({})
const routesLoading = ref(false)
const routesError = ref('')
const savingScene = ref('')

async function loadRoutes() {
  routesLoading.value = true
  routesError.value = ''
  try {
    const res = await request('/ai/routes')
    const results = Array.isArray(res) ? res : (res?.items || [])
    for (const item of results) {
      const code = item?.scene || item?.sceneCode
      if (!code) continue
      routesState[code] = {
        primaryModelId: item.primaryModelId != null ? String(item.primaryModelId) : '',
        fallbackModelId: item.fallbackModelId != null ? String(item.fallbackModelId) : '',
        systemPrompt: item.systemPrompt || '',
        promptVersion: item.promptVersion ?? 1,
        updatedAt: item.updatedAt || null
      }
    }
  } catch (e) {
    routesError.value = errorMessage(e)
  } finally {
    routesLoading.value = false
  }
}

function modelOptionsForScene(sceneCode) {
  const isEmbed = sceneCode === 'embedding'
  return modelsLoad.data.value
    .filter(m => (isEmbed ? m.modelType === 'embedding' : m.modelType !== 'embedding'))
    .map(m => ({
      value: String(m.id),
      label: `${m.modelName} (${providerNameMap.value[m.providerId] || '供应商 #' + m.providerId})`
    }))
}

async function saveRoute(sceneCode) {
  const state = routesState[sceneCode]
  if (!state) return
  savingScene.value = sceneCode
  notice.value = ''
  errorNotice.value = ''
  try {
    const updated = await put(`/ai/routes/${sceneCode}`, {
      primaryModelId: state.primaryModelId ? Number(state.primaryModelId) : null,
      fallbackModelId: state.fallbackModelId ? Number(state.fallbackModelId) : null,
      systemPrompt: state.systemPrompt
    })
    if (updated) {
      state.promptVersion = updated.promptVersion ?? state.promptVersion
      state.updatedAt = updated.updatedAt || new Date().toISOString()
    }
    notice.value = `场景「${sceneLabelMap[sceneCode] || sceneCode}」路由已保存。`
  } catch (e) {
    errorNotice.value = errorMessage(e)
  } finally {
    savingScene.value = ''
  }
}

// --- Tab 3: Usage ---
const usageFilters = reactive({ from: '', to: '' })
const usageLoad = useLoad(null, () => request('/ai/usage', { query: usageFilters }))

const usageChartOption = computed(() => {
  const daily = usageLoad.data.value?.daily || usageLoad.data.value?.trend || []
  const dates = daily.map(d => d.date || d.day)
  const tokens = daily.map(d => d.totalTokens ?? d.tokens ?? 0)
  const costs = daily.map(d => Number(d.estimatedCost ?? d.cost ?? 0))
  return {
    tooltip: { trigger: 'axis' },
    legend: { data: ['总 Tokens', '预估费用 (元)'], bottom: 0 },
    grid: { left: 56, right: 56, top: 20, bottom: 36 },
    xAxis: { type: 'category', data: dates },
    yAxis: [
      { type: 'value', name: 'Tokens' },
      { type: 'value', name: '费用 (元)' }
    ],
    series: [
      { name: '总 Tokens', type: 'bar', data: tokens, itemStyle: { color: '#1F4FD8', borderRadius: [3, 3, 0, 0] } },
      { name: '预估费用 (元)', type: 'line', yAxisIndex: 1, data: costs, smooth: true, itemStyle: { color: '#D97706' } }
    ]
  }
})

const breakdownSceneCols = [
  { key: 'scene', label: '场景', minWidth: 120 },
  { key: 'calls', label: '调用次数', width: 100, align: 'right' },
  { key: 'totalTokens', label: '总 Tokens', width: 120, align: 'right' },
  { key: 'estimatedCost', label: '预估费用', width: 110, align: 'right' }
]
const breakdownModelCols = [
  { key: 'modelName', label: '模型', minWidth: 150 },
  { key: 'calls', label: '调用次数', width: 100, align: 'right' },
  { key: 'totalTokens', label: '总 Tokens', width: 120, align: 'right' },
  { key: 'estimatedCost', label: '预估费用', width: 110, align: 'right' }
]

// --- Tab 4: Logs ---
const logFilters = reactive({ scene: '', status: '', search: '' })
const logsLoad = useLoad([], async () => {
  const res = await request('/ai/logs', { query: logFilters })
  return Array.isArray(res) ? res : (res?.items || [])
})

const logColumns = [
  { key: 'createdAt', label: '时间', width: 150, nowrap: true, format: v => formatDate(v, true) },
  { key: 'scene', label: '场景', width: 96, nowrap: true },
  { key: 'modelName', label: '模型', minWidth: 140 },
  { key: 'username', label: '用户', width: 100 },
  { key: 'totalTokens', label: 'Tokens', width: 96, align: 'right' },
  { key: 'latencyMs', label: '耗时(ms)', width: 92, align: 'right' },
  { key: 'estimatedCost', label: '费用', width: 88, align: 'right' },
  { key: 'status', label: '状态', width: 88, nowrap: true },
  { key: 'errorMessage', label: '错误信息', minWidth: 180 }
]

const logSceneOptions = sceneList.map(s => ({ value: s.code, label: s.label }))
const logStatusOptions = [
  { value: 'SUCCESS', label: '成功' },
  { value: 'FALLBACK', label: '已降级' },
  { value: 'FAILED', label: '失败' }
]

function resetLogFilters() {
  logFilters.scene = ''
  logFilters.status = ''
  logFilters.search = ''
  logsLoad.load()
}

watch(activeTab, tab => {
  if (tab === 'routes' && !Object.keys(routesState).length) loadRoutes()
  if (tab === 'usage' && !usageLoad.data.value) usageLoad.load()
  if (tab === 'logs' && !logsLoad.data.value.length) logsLoad.load()
})

onMounted(() => {
  presetsLoad.load()
  providersLoad.load()
  modelsLoad.load()
})
</script>

<template>
  <PageHeader title="模型管理" description="配置多类型模型供应商（API / MCP / CLI）、业务场景路由、用量统计与调用审计日志。">
    <template v-if="activeTab === 'providers'">
      <UiButton variant="secondary" icon="plus" @click="openModelDrawer()">新增模型</UiButton>
      <UiButton variant="primary" icon="plus" @click="openProviderDrawer()">新增供应商</UiButton>
    </template>
    <UiButton v-else-if="activeTab === 'routes'" variant="secondary" @click="loadRoutes">刷新路由</UiButton>
    <UiButton v-else-if="activeTab === 'usage'" variant="secondary" @click="usageLoad.load">刷新统计</UiButton>
    <UiButton v-else variant="secondary" @click="logsLoad.load">刷新日志</UiButton>
  </PageHeader>

  <UiTabs v-model="activeTab" :tabs="tabs" />
  <p v-if="notice" class="notice ok" role="status">{{ notice }}</p>
  <p v-if="errorNotice" class="notice danger" role="alert">{{ errorNotice }}</p>

  <!-- TAB 1: Providers & Models -->
  <div v-if="activeTab === 'providers'" class="page-stack">
    <UiPanel title="快速接入预设" subtitle="点击内置预设卡片自动填充接入参数，保存后可一键添加推荐模型。">
      <div v-if="presetsLoad.data.value.length" class="preset-grid">
        <button
          v-for="preset in presetsLoad.data.value"
          :key="preset.code || preset.presetCode || preset.name"
          type="button"
          class="preset-card"
          @click="openProviderDrawer(null, preset)"
        >
          <div class="preset-head">
            <strong>{{ preset.name }}</strong>
            <UiTag :tone="adapterMap[preset.adapterType]?.tone || 'neutral'">{{ preset.adapterType || 'API' }}</UiTag>
          </div>
          <p class="muted preset-desc">{{ preset.description || preset.baseUrl || preset.cliCommand || preset.mcpEndpoint || '自定义接入参数' }}</p>
        </button>
      </div>
      <p v-else class="muted" style="font-size: 13px">暂无内置预设，请点击右上角「新增供应商」手动配置。</p>
    </UiPanel>

    <UiPanel v-if="quickAddProvider" :title="`推荐模型一键添加 · ${quickAddProvider.name}`">
      <template #actions>
        <UiButton variant="ghost" size="sm" @click="quickAddProvider = null">关闭</UiButton>
      </template>
      <div class="action-row" style="flex-wrap: wrap">
        <UiButton
          v-for="m in quickAddProvider.models"
          :key="typeof m === 'string' ? m : m.modelName"
          size="sm"
          icon="plus"
          :loading="quickAddingModel === (typeof m === 'string' ? m : m.modelName)"
          @click="oneClickAddModel(m)"
        >
          {{ typeof m === 'string' ? m : m.modelName }}
        </UiButton>
      </div>
    </UiPanel>

    <UiPanel title="已配置供应商" flush>
      <DataTable
        :columns="providerColumns"
        :rows="providersLoad.data.value"
        :loading="providersLoad.loading.value"
        :error="providersLoad.error.value"
        empty-title="暂无模型供应商"
        empty-description="可从上方预设快速添加，或点击「新增供应商」。"
        @retry="providersLoad.load"
      >
        <template #cell-adapterType="{ value }">
          <UiTag :tone="adapterMap[value]?.tone || 'neutral'">{{ adapterMap[value]?.label || value || 'API' }}</UiTag>
        </template>
        <template #cell-endpoint="{ row }">
          <span class="mono">{{ row.baseUrl || row.mcpEndpoint || row.cliCommand || '—' }}</span>
        </template>
        <template #cell-maskedApiKey="{ row }">
          <span class="mono muted">{{ row.maskedApiKey || row.apiKeyMasked || '—' }}</span>
        </template>
        <template #cell-dailyTokenLimit="{ value }">
          <span class="num">{{ value != null ? Number(value).toLocaleString() : '不限' }}</span>
        </template>
        <template #cell-enabled="{ value }">
          <UiTag :tone="value ? 'green' : 'neutral'" dot>{{ value ? '启用' : '停用' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <div class="action-row" style="justify-content: flex-end">
            <UiButton variant="ghost" size="sm" :loading="testingId === row.id" @click="testProvider(row)">测试连接</UiButton>
            <UiButton variant="ghost" size="sm" @click="openProviderDrawer(row)">编辑</UiButton>
            <UiButton variant="ghost" size="sm" @click="deleteProvider(row)">删除</UiButton>
          </div>
        </template>
      </DataTable>
    </UiPanel>

    <UiPanel title="模型列表" flush>
      <DataTable
        :columns="modelColumns"
        :rows="modelsLoad.data.value"
        :loading="modelsLoad.loading.value"
        :error="modelsLoad.error.value"
        empty-title="暂无模型"
        empty-description="先配置供应商，再添加可用模型。"
        @retry="modelsLoad.load"
      >
        <template #cell-modelName="{ value }"><span class="mono">{{ value }}</span></template>
        <template #cell-providerName="{ row }">{{ row.providerName || providerNameMap[row.providerId] || ('#' + row.providerId) }}</template>
        <template #cell-modelType="{ value }">
          <UiTag :tone="value === 'embedding' ? 'amber' : 'blue'">{{ value || 'chat' }}</UiTag>
        </template>
        <template #cell-contextLength="{ value }"><span class="num">{{ value ? Number(value).toLocaleString() : '—' }}</span></template>
        <template #cell-price="{ row }">
          <span class="num">{{ Number(row.inputPricePer1k || 0).toFixed(4) }} / {{ Number(row.outputPricePer1k || 0).toFixed(4) }}</span>
        </template>
        <template #cell-enabled="{ value }">
          <UiTag :tone="value ? 'green' : 'neutral'" dot>{{ value ? '启用' : '停用' }}</UiTag>
        </template>
        <template #cell-actions="{ row }">
          <div class="action-row" style="justify-content: flex-end">
            <UiButton variant="ghost" size="sm" @click="openModelDrawer(row)">编辑</UiButton>
            <UiButton variant="ghost" size="sm" @click="deleteModel(row)">删除</UiButton>
          </div>
        </template>
      </DataTable>
    </UiPanel>
  </div>

  <!-- TAB 2: Scene Routes -->
  <div v-else-if="activeTab === 'routes'" class="page-stack">
    <p v-if="routesError" class="notice danger">{{ routesError }}</p>
    <div class="route-grid">
      <UiPanel v-for="scene in sceneList" :key="scene.code" :title="scene.label" :subtitle="scene.desc">
        <template #actions>
          <span v-if="routesState[scene.code]" class="muted num" style="font-size: 12px">
            V{{ routesState[scene.code].promptVersion ?? 1 }}
            <template v-if="routesState[scene.code].updatedAt"> · {{ formatDate(routesState[scene.code].updatedAt, true) }}</template>
          </span>
        </template>
        <div v-if="routesState[scene.code]" class="form-stack">
          <div class="form-row-2">
            <UiSelect
              v-model="routesState[scene.code].primaryModelId"
              label="主模型"
              :options="modelOptionsForScene(scene.code)"
              placeholder="未配置（使用本地规则降级）"
            />
            <UiSelect
              v-model="routesState[scene.code].fallbackModelId"
              label="备用模型"
              :options="modelOptionsForScene(scene.code)"
              placeholder="无备用模型"
            />
          </div>
          <UiInput
            v-model="routesState[scene.code].systemPrompt"
            label="系统提示词 (System Prompt)"
            type="textarea"
            rows="4"
            placeholder="输入该业务场景的系统提示词…"
          />
          <div class="action-row" style="justify-content: flex-end">
            <UiButton variant="primary" size="sm" :loading="savingScene === scene.code" @click="saveRoute(scene.code)">保存路由</UiButton>
          </div>
        </div>
        <p v-else class="muted" style="font-size: 13px">正在加载路由配置…</p>
      </UiPanel>
    </div>
  </div>

  <!-- TAB 3: Usage -->
  <div v-else-if="activeTab === 'usage'" class="page-stack">
    <FilterBar show-submit @submit="usageLoad.load">
      <UiInput v-model="usageFilters.from" label="开始日期" type="date" />
      <UiInput v-model="usageFilters.to" label="结束日期" type="date" />
    </FilterBar>

    <div class="stat-grid">
      <UiStat label="总调用次数" :value="usageLoad.data.value?.totalCalls ?? 0" />
      <UiStat label="总 Tokens" :value="usageLoad.data.value?.totalTokens != null ? Number(usageLoad.data.value.totalTokens).toLocaleString() : '0'" />
      <UiStat label="预估费用" :value="usageLoad.data.value?.estimatedCost != null ? Number(usageLoad.data.value.estimatedCost).toFixed(4) : '0.0000'" unit="元" tone="amber" />
      <UiStat
        label="成功率"
        :value="usageLoad.data.value?.successRate != null ? Number(usageLoad.data.value.successRate).toFixed(1) : '—'"
        unit="%"
        tone="green"
      />
    </div>

    <UiPanel title="每日 Tokens 与费用趋势">
      <UiChart :option="usageChartOption" :height="260" aria-label="每日用量趋势图" />
    </UiPanel>

    <div class="form-row-2">
      <UiPanel title="按场景分布" flush>
        <DataTable
          :columns="breakdownSceneCols"
          :rows="usageLoad.data.value?.byScene || []"
          :loading="usageLoad.loading.value"
          compact
          empty-title="暂无场景用量数据"
        >
          <template #cell-scene="{ value }">{{ sceneLabelMap[value] || value || '—' }}</template>
          <template #cell-totalTokens="{ value }"><span class="num">{{ Number(value || 0).toLocaleString() }}</span></template>
          <template #cell-estimatedCost="{ value }"><span class="num">{{ Number(value || 0).toFixed(4) }}</span></template>
        </DataTable>
      </UiPanel>
      <UiPanel title="按模型分布" flush>
        <DataTable
          :columns="breakdownModelCols"
          :rows="usageLoad.data.value?.byModel || []"
          :loading="usageLoad.loading.value"
          compact
          empty-title="暂无模型用量数据"
        >
          <template #cell-modelName="{ value }"><span class="mono">{{ value || '—' }}</span></template>
          <template #cell-totalTokens="{ value }"><span class="num">{{ Number(value || 0).toLocaleString() }}</span></template>
          <template #cell-estimatedCost="{ value }"><span class="num">{{ Number(value || 0).toFixed(4) }}</span></template>
        </DataTable>
      </UiPanel>
    </div>
  </div>

  <!-- TAB 4: Logs -->
  <div v-else class="page-stack">
    <FilterBar show-submit show-reset @submit="logsLoad.load" @reset="resetLogFilters">
      <UiSelect v-model="logFilters.scene" label="场景" :options="logSceneOptions" placeholder="全部场景" />
      <UiSelect v-model="logFilters.status" label="状态" :options="logStatusOptions" placeholder="全部状态" />
      <UiInput v-model.trim="logFilters.search" class="filter-grow" label="关键词" icon="search" placeholder="搜索模型名、用户或错误信息" />
    </FilterBar>

    <UiPanel flush>
      <DataTable
        :columns="logColumns"
        :rows="logsLoad.data.value"
        :loading="logsLoad.loading.value"
        :error="logsLoad.error.value"
        empty-title="暂无调用日志"
        @retry="logsLoad.load"
      >
        <template #cell-scene="{ value }">{{ sceneLabelMap[value] || value || '—' }}</template>
        <template #cell-modelName="{ value }"><span class="mono">{{ value || '—' }}</span></template>
        <template #cell-totalTokens="{ value }"><span class="num">{{ value != null ? Number(value).toLocaleString() : '—' }}</span></template>
        <template #cell-latencyMs="{ value }"><span class="num">{{ value ?? '—' }}</span></template>
        <template #cell-estimatedCost="{ value }"><span class="num">{{ value != null ? Number(value).toFixed(4) : '—' }}</span></template>
        <template #cell-status="{ value }">
          <UiTag :tone="value === 'SUCCESS' ? 'green' : value === 'FALLBACK' ? 'amber' : 'red'" dot>
            {{ value === 'SUCCESS' ? '成功' : value === 'FALLBACK' ? '已降级' : (value || '失败') }}
          </UiTag>
        </template>
        <template #cell-errorMessage="{ value }">
          <span class="muted" style="font-size: 12px">{{ value || '—' }}</span>
        </template>
      </DataTable>
    </UiPanel>
  </div>

  <!-- Add / Edit Provider Drawer -->
  <UiDrawer
    v-if="providerOpen"
    :title="providerEditing ? '编辑模型供应商' : '新增模型供应商'"
    :subtitle="activePreset ? `基于预设：${activePreset.name}` : '配置 API、MCP 或本地 CLI 供应商接入'"
    @close="providerOpen = false"
  >
    <form id="provider-form" class="form-stack" @submit.prevent="saveProvider">
      <p v-if="providerError" class="notice danger">{{ providerError }}</p>
      <UiInput v-model.trim="providerForm.name" label="供应商名称 *" required placeholder="如 DeepSeek 生产环境" />
      <UiSelect v-model="providerForm.adapterType" label="接入方式 *" :options="adapterOptions" />
      <UiInput
        v-if="providerForm.adapterType === 'OPENAI_API'"
        v-model.trim="providerForm.baseUrl"
        label="Base URL"
        placeholder="https://api.deepseek.com/v1"
      />
      <UiInput
        v-if="providerForm.adapterType === 'MCP'"
        v-model.trim="providerForm.mcpEndpoint"
        label="MCP Endpoint"
        placeholder="http://localhost:3100/mcp"
      />
      <UiInput
        v-if="providerForm.adapterType === 'CLI'"
        v-model.trim="providerForm.cliCommand"
        label="CLI 命令模板"
        placeholder="如 claude -p {prompt} 或 codex exec"
      />
      <UiInput
        v-if="providerForm.adapterType !== 'CLI'"
        v-model.trim="providerForm.apiKey"
        :label="providerForm.adapterType === 'MCP' ? 'Bearer Token / API Key（可选）' : 'API Key'"
        type="password"
        :placeholder="providerEditing ? '留空表示保持原密钥不变' : '输入密钥（将加密存储）'"
      />
      <UiInput
        v-model="providerForm.dailyTokenLimit"
        label="每日 Token 上限（留空不限）"
        type="number"
        min="0"
        placeholder="如 1000000"
      />
      <label class="check-label"><input v-model="providerForm.enabled" type="checkbox" /> 启用该供应商</label>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="providerOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="provider-form" :loading="providerPending">保存</UiButton>
    </template>
  </UiDrawer>

  <!-- Add / Edit Model Drawer -->
  <UiDrawer v-if="modelOpen" :title="modelEditing ? '编辑模型' : '新增模型'" @close="modelOpen = false">
    <form id="model-form" class="form-stack" @submit.prevent="saveModel">
      <p v-if="modelError" class="notice danger">{{ modelError }}</p>
      <UiSelect v-model="modelForm.providerId" label="所属供应商 *" :options="providerOptions" placeholder="选择供应商" />
      <UiInput v-model.trim="modelForm.modelName" label="模型标识 *" required placeholder="如 deepseek-chat / qwen-plus / text-embedding-v3" />
      <div class="form-row-2">
        <UiSelect v-model="modelForm.modelType" label="模型类型" :options="modelTypeOptions" />
        <UiInput v-model="modelForm.contextLength" label="上下文长度" type="number" min="512" step="512" />
      </div>
      <div class="form-row-2">
        <UiInput v-model="modelForm.inputPricePer1k" label="输入单价 (/1k tokens)" type="number" min="0" step="0.0001" />
        <UiInput v-model="modelForm.outputPricePer1k" label="输出单价 (/1k tokens)" type="number" min="0" step="0.0001" />
      </div>
      <label class="check-label"><input v-model="modelForm.enabled" type="checkbox" /> 启用该模型</label>
    </form>
    <template #footer>
      <UiButton variant="ghost" @click="modelOpen = false">取消</UiButton>
      <UiButton variant="primary" type="submit" form="model-form" :loading="modelPending">保存</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.page-stack { display: flex; flex-direction: column; gap: 14px; }
.form-stack { display: flex; flex-direction: column; gap: 12px; }
.form-row-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.preset-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 10px; }
.preset-card {
  text-align: left;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: border-color 0.15s ease, background 0.15s ease;
}
.preset-card:hover { border-color: var(--brand); background: var(--brand-soft); }
.preset-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 13px; color: var(--ink-900); }
.preset-desc { font-size: 12px; margin: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.route-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(420px, 1fr)); gap: 14px; }
.stat-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.check-label { display: inline-flex; align-items: center; gap: 8px; font-size: 13px; color: var(--ink-700); }
@media (max-width: 900px) {
  .stat-grid, .form-row-2, .route-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
