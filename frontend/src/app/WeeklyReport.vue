<script setup>
import { reactive, ref } from 'vue'
import { post } from '../shared/api'
import MarkdownView from '../shared/MarkdownView.vue'
import { PageHeader, UiButton, UiPanel, UiTag } from '../shared/ui'

function formatDate(d) {
  return d.toISOString().slice(0, 10)
}

const today = new Date()
const weekAgo = new Date(today.getTime() - 6 * 86400 * 1000)

const form = reactive({
  type: 'comprehensive',
  from: formatDate(weekAgo),
  to: formatDate(today),
  focus: ''
})

const loading = ref(false)
const error = ref('')
const copied = ref(false)
const showRaw = ref(false)
const report = ref(null)

async function generate() {
  loading.value = true
  error.value = ''
  copied.value = false
  try {
    report.value = await post('/ai/reports/generate', {
      type: form.type,
      from: form.from,
      to: form.to,
      focus: form.focus
    })
  } catch (e) {
    error.value = e.message || '周报生成失败'
  } finally {
    loading.value = false
  }
}

async function copyMarkdown() {
  if (!report.value?.markdown) return
  try {
    await navigator.clipboard.writeText(report.value.markdown)
    copied.value = true
    setTimeout(() => { copied.value = false }, 2000)
  } catch {
    error.value = '复制失败，请手动全选复制'
  }
}

function downloadMarkdown() {
  if (!report.value?.markdown) return
  const blob = new Blob([report.value.markdown], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${report.value.title || '周报'}_${report.value.from}_${report.value.to}.md`
  a.click()
  URL.revokeObjectURL(url)
}
</script>

<template>
  <PageHeader title="AI 运营周报" description="汇总生产执行、品质异常与班组绩效真实数据，一键生成例会周报" />

  <UiPanel title="生成条件">
    <div class="report-form">
      <label class="field">
        <span>周报类型</span>
        <select v-model="form.type" class="ctrl">
          <option value="comprehensive">制造运营综合周报</option>
          <option value="quality">品质管理周报</option>
          <option value="production">生产执行周报</option>
        </select>
      </label>
      <label class="field">
        <span>开始日期</span>
        <input v-model="form.from" type="date" class="ctrl" />
      </label>
      <label class="field">
        <span>结束日期</span>
        <input v-model="form.to" type="date" class="ctrl" />
      </label>
      <label class="field field-wide">
        <span>重点关注方向（可选）</span>
        <input v-model="form.focus" type="text" class="ctrl" placeholder="例如：重点分析超期异常单和 A 线良率波动" />
      </label>
      <div class="field-action">
        <UiButton :disabled="loading" @click="generate">{{ loading ? '生成中...' : '一键生成周报' }}</UiButton>
      </div>
    </div>
  </UiPanel>

  <div v-if="error" class="alert-box" style="margin-top: 12px;">{{ error }}</div>

  <UiPanel v-if="report" :title="report.title" style="margin-top: 16px;">
    <template #actions>
      <UiTag :tone="report.mode === 'llm' ? 'success' : 'neutral'">
        {{ report.mode === 'llm' ? `模型生成 · ${report.model}` : '结构化模板汇总' }}
      </UiTag>
      <UiButton variant="ghost" @click="showRaw = !showRaw">{{ showRaw ? '排版视图' : '查看源码' }}</UiButton>
      <UiButton variant="ghost" @click="copyMarkdown">{{ copied ? '已复制' : '复制 Markdown' }}</UiButton>
      <UiButton variant="ghost" @click="downloadMarkdown">导出 .md</UiButton>
    </template>
    <pre v-if="showRaw" class="md-preview">{{ report.markdown }}</pre>
    <div v-else class="md-rendered">
      <MarkdownView :content="report.markdown" />
    </div>
  </UiPanel>
</template>

<style scoped>
.report-form { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; align-items: end; }
.field { display: flex; flex-direction: column; gap: 6px; font-size: 12px; color: var(--ink-600); }
.field-wide { grid-column: span 2; }
.ctrl { height: 34px; padding: 0 10px; border: 1px solid var(--line-default); border-radius: 6px; font-size: 13px; background: #fff; color: var(--ink-900); }
.field-action { display: flex; justify-content: flex-end; }
.md-rendered { padding: 6px 4px; }
.md-preview { margin: 0; padding: 14px; background: var(--surface-subtle, #F7F8FA); border: 1px solid var(--line-subtle); border-radius: 6px; white-space: pre-wrap; word-break: break-word; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; line-height: 1.65; color: var(--ink-900); }
.alert-box { padding: 10px 14px; border: 1px solid #FECDCA; background: #FEF3F2; color: #B42318; border-radius: 6px; font-size: 13px; }
</style>
