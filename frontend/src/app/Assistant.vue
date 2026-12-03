<script setup>
import { computed, nextTick, onDeactivated, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { can, errorMessage, post } from '../shared/api'
import UiIcon from '../shared/UiIcon.vue'
import MarkdownView from '../shared/MarkdownView.vue'
import { EmptyState, UiButton, UiDrawer, UiTag } from '../shared/ui'
import AssistantSources from './AssistantSources.vue'

const route = useRoute()
const canUseAgent = computed(() =>
  can('analytics.read') || can('docs.read') || can('quality.read') || can('production.read')
)

const quickActions = [
  '查询今日生产进度',
  '查看当前超期或即将超期的品质异常单',
  '查询 30 天内即将过期的员工技能证书',
  '汇总近 7 天各产品报工产量与一次良率'
]

const STORAGE_KEY = 'peraon_agent_threads_v1'
function loadStoredThreads() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    const parsed = raw ? JSON.parse(raw) : []
    return Array.isArray(parsed) ? parsed.map(t => ({ ...t, busy: false })) : []
  } catch { return [] }
}
const threads = ref(loadStoredThreads())
const selectedId = ref(threads.value[0]?.id ?? null)
const selectedTurn = ref(null)
const highlightedCitation = ref(null)
const draft = reactive({ question: '', context: '', ticketId: null })
const active = computed(() => threads.value.find(thread => thread.id === selectedId.value) || draft)
const turns = computed(() => active.value.turns || [])
const busy = computed(() => Boolean(active.value.busy))
const sourceTurn = computed(() => turns.value.find(turn => turn.id === selectedTurn.value) || turns.value.at(-1))
const drawer = ref('')
const questionInput = ref()
const transcript = ref()
let nextId = threads.value.reduce((m, t) => Math.max(m, Number(t.id) || 0, ...(t.turns || []).map(x => Number(x.id) || 0)), 0)

watch(threads, (val) => {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(val.slice(0, 30)))
  } catch { /* ignore quota errors */ }
}, { deep: true })

function newChat(query = {}, focus = false) {
  selectedId.value = null
  selectedTurn.value = null
  highlightedCitation.value = null
  drawer.value = ''
  Object.assign(draft, {
    question: String(query.prompt || query.question || ''),
    context: String(query.context || ''),
    ticketId: Number(query.ticketId) || null
  })
  if (focus) nextTick(() => questionInput.value?.focus())
}

watch(() => route.query, query => {
  if (route.path === '/app/assistant' && Object.keys(query).length) {
    newChat(query, true)
  }
}, { immediate: true })

onDeactivated(() => { drawer.value = '' })

function selectThread(id) {
  selectedId.value = id
  selectedTurn.value = null
  highlightedCitation.value = null
  drawer.value = ''
  scrollToLatest()
}

function scrollToLatest() {
  nextTick(() => { if (transcript.value) transcript.value.scrollTop = transcript.value.scrollHeight })
}

function showSources(turn, citationNum = null) {
  selectedTurn.value = turn.id
  highlightedCitation.value = citationNum
  if (matchMedia('(max-width: 1050px)').matches) drawer.value = 'sources'
}

function modeBadge(answer) {
  if (!answer) return null
  if (answer.fallback || answer.mode === 'FALLBACK') {
    return { label: '已切换备用模型', tone: 'amber' }
  }
  if (answer.generated === false || answer.mode === 'LOCAL_RULES' || answer.mode === 'RULE') {
    return { label: '本地规则模式', tone: 'neutral' }
  }
  return { label: '模型生成', tone: 'blue' }
}

function parseAnswerParts(text) {
  if (!text) return []
  const parts = []
  const regex = /\[(\d+)\]/g
  let lastIndex = 0
  let match
  while ((match = regex.exec(text)) !== null) {
    if (match.index > lastIndex) {
      parts.push({ type: 'text', value: text.slice(lastIndex, match.index) })
    }
    parts.push({ type: 'cite', num: Number(match[1]), value: match[0] })
    lastIndex = regex.lastIndex
  }
  if (lastIndex < text.length) {
    parts.push({ type: 'text', value: text.slice(lastIndex) })
  }
  return parts
}

function formatTraceArgs(args) {
  if (!args) return ''
  if (typeof args === 'string') return args
  try { return JSON.stringify(args) } catch { return String(args) }
}

async function streamAgentChat(payload, turn) {
  const response = await fetch('/api/ai/agent/chat/stream', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify(payload)
  })
  if (!response.ok || !response.body) {
    throw new Error(`HTTP ${response.status}`)
  }
  const contentType = response.headers.get('Content-Type') || ''
  if (contentType.includes('application/json')) {
    const data = await response.json()
    turn.answer = normalizeAnswer(data)
    return
  }

  turn.answer = {
    answer: '',
    modelName: '',
    mode: '',
    generated: true,
    fallback: false,
    toolTraces: [],
    citations: [],
    metrics: null
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let currentEvent = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const lines = buffer.split(/\r?\n/)
    buffer = lines.pop() || ''

    for (const rawLine of lines) {
      const line = rawLine.trim()
      if (!line) {
        currentEvent = ''
        continue
      }
      if (line.startsWith('event:')) {
        currentEvent = line.slice(6).trim()
        continue
      }
      if (!line.startsWith('data:')) continue
      const dataStr = line.slice(5).trim()
      if (!dataStr || dataStr === '[DONE]') continue
      try {
        const evt = JSON.parse(dataStr)
        applyStreamEvent(turn.answer, evt, currentEvent)
      } catch {
        turn.answer.answer += dataStr
      }
      scrollToLatest()
    }
  }
}

function applyStreamEvent(target, evt, eventName) {
  const type = evt.type || eventName
  if (type === 'delta' || type === 'token' || typeof evt.delta === 'string') {
    target.answer += (evt.delta ?? evt.content ?? evt.text ?? '')
    return
  }
  if (type === 'tool' || type === 'tool_trace' || evt.toolName) {
    target.toolTraces.push(evt.trace || evt)
    return
  }
  if (type === 'citations' || Array.isArray(evt.citations)) {
    target.citations = evt.citations || []
  }
  if (evt.toolTraces && Array.isArray(evt.toolTraces)) {
    target.toolTraces = evt.toolTraces
  }
  if (evt.metrics) target.metrics = evt.metrics
  if (evt.modelName || evt.model) target.modelName = evt.modelName || evt.model
  if (evt.mode) target.mode = evt.mode
  if (evt.generated !== undefined) target.generated = evt.generated
  if (evt.fallback !== undefined) target.fallback = evt.fallback
  if (typeof evt.answer === 'string' && evt.answer) target.answer = evt.answer
}

function normalizeAnswer(data) {
  return {
    answer: data?.answer ?? data?.content ?? '',
    modelName: data?.modelName || data?.model || '',
    mode: data?.mode || '',
    generated: data?.generated ?? true,
    fallback: Boolean(data?.fallback),
    toolTraces: Array.isArray(data?.toolTraces) ? data.toolTraces : [],
    citations: Array.isArray(data?.citations) ? data.citations : [],
    metrics: data?.metrics || null
  }
}

async function ask(previous = null, presetPrompt = null) {
  const question = presetPrompt || previous?.payload.message || active.value.question.trim()
  if (!question || busy.value) return
  if (!selectedId.value) {
    const id = ++nextId
    threads.value.unshift({
      id,
      title: question,
      question: '',
      context: draft.context,
      ticketId: draft.ticketId,
      turns: [],
      busy: false
    })
    selectedId.value = id
  }
  const thread = active.value
  const payload = previous?.payload || {
    message: question,
    context: thread.context || undefined,
    ticketId: thread.ticketId || undefined,
    history: thread.turns
      .filter(t => t.answer?.answer)
      .slice(-6)
      .flatMap(t => [
        { role: 'user', content: t.payload.message },
        { role: 'assistant', content: t.answer.answer }
      ])
  }
  if (!previous) {
    thread.turns.push({ id: ++nextId, payload, answer: null, error: '' })
    thread.question = ''
  }
  const turn = previous || thread.turns.at(-1)
  selectedTurn.value = turn.id
  highlightedCitation.value = null
  turn.error = ''
  thread.busy = true
  scrollToLatest()

  try {
    await streamAgentChat(payload, turn)
  } catch {
    try {
      const fallbackRes = await post('/ai/agent/chat', payload)
      turn.answer = normalizeAnswer(fallbackRes)
    } catch (failure) {
      turn.answer = null
      turn.error = errorMessage(failure)
    }
  } finally {
    thread.busy = false
    if (selectedId.value === thread.id) scrollToLatest()
  }
}
</script>

<template>
  <section v-if="!canUseAgent" class="panel">
    <EmptyState icon="shield" title="当前账号没有 AI 助手权限" description="请联系管理员开通生产、品质或资料查看权限。" />
  </section>
  <div v-else class="assistant-workspace">
    <aside class="chat-sidebar" aria-label="会话">
      <UiButton icon="plus" block @click="newChat({}, true)">新建会话</UiButton>
      <p class="nav-section-label" style="margin-top: 12px">会话历史</p>
      <p v-if="!threads.length" class="muted" style="font-size: 12px; padding: 4px 8px">暂无会话</p>
      <button
        v-for="thread in threads"
        :key="thread.id"
        class="thread-btn"
        type="button"
        :class="{ active: thread.id === selectedId }"
        :title="thread.title"
        @click="selectThread(thread.id)"
      >{{ thread.title }}</button>
    </aside>

    <section class="chat-main" aria-label="业务智能体">
      <header class="chat-header">
        <div class="chat-title-row">
          <h1>业务智能体</h1>
          <UiTag v-if="active.context" tone="blue">{{ active.context }}</UiTag>
        </div>
        <div class="action-row">
          <UiButton size="sm" icon="history" class="drawer-button" @click="drawer = 'threads'">会话</UiButton>
          <UiButton size="sm" icon="book" class="drawer-button" @click="drawer = 'sources'">来源</UiButton>
        </div>
      </header>

      <div ref="transcript" class="chat-messages" aria-live="polite">
        <div v-if="!turns.length" class="empty-state" style="margin: auto">
          <UiIcon name="sparkles" :size="20" class="empty-icon" />
          <strong>生产与品质业务智能体</strong>
          <p class="muted" style="font-size: 13px; margin: 2px 0 8px">支持实时查询生产进度、品质异常、交期风险与受控知识库。</p>
          <div class="action-row" style="justify-content: center; flex-wrap: wrap">
            <UiButton v-for="chip in quickActions" :key="chip" size="sm" @click="ask(null, chip)">{{ chip }}</UiButton>
          </div>
        </div>

        <div v-for="turn in turns" :key="turn.id" class="chat-turn">
          <div class="chat-msg user">{{ turn.payload.message }}</div>

          <div v-if="turn.answer" class="chat-msg">
            <div class="answer-meta">
              <UiTag v-if="modeBadge(turn.answer)" :tone="modeBadge(turn.answer).tone">{{ modeBadge(turn.answer).label }}</UiTag>
              <span v-if="turn.answer.modelName" class="mono muted" style="font-size: 12px">{{ turn.answer.modelName }}</span>
            </div>

            <details v-if="turn.answer.toolTraces?.length" class="tool-traces">
              <summary class="tool-traces-summary">
                工具调用过程（{{ turn.answer.toolTraces.length }} 步）
              </summary>
              <ul class="trace-list">
                <li v-for="(trace, idx) in turn.answer.toolTraces" :key="idx" class="trace-item">
                  <div class="trace-head">
                    <strong class="mono">{{ trace.toolName || trace.name || 'tool' }}</strong>
                    <span v-if="trace.durationMs != null" class="muted num">{{ trace.durationMs }} ms</span>
                  </div>
                  <div v-if="trace.arguments || trace.args" class="trace-args mono">{{ formatTraceArgs(trace.arguments || trace.args) }}</div>
                  <div v-if="trace.summary || trace.resultSummary" class="trace-summary">{{ trace.summary || trace.resultSummary }}</div>
                </li>
              </ul>
            </details>

            <div class="answer-body">
              <MarkdownView :content="turn.answer.answer" @cite="num => showSources(turn, num)" />
            </div>

            <div v-if="turn.answer.metrics || turn.answer.citations?.length" style="margin-top: 8px">
              <UiButton size="sm" icon="book" @click="showSources(turn)">查看来源（{{ turn.answer.citations?.length || 0 }}）</UiButton>
            </div>
          </div>

          <div v-else-if="turn.error" class="chat-msg">
            <p class="notice danger" role="alert">{{ turn.error }}</p>
            <div style="margin-top: 8px"><UiButton size="sm" :disabled="busy" @click="ask(turn)">重试</UiButton></div>
          </div>

          <div v-else class="chat-msg muted" role="status">
            <UiIcon name="loader" class="spin" :size="14" /> 正在调用业务工具并生成分析…
          </div>
        </div>
      </div>

      <form class="composer-box" @submit.prevent="ask()">
        <div class="quick-bar">
          <RouterLink v-if="active.ticketId" :to="'/app/quality/' + active.ticketId" style="font-size: 12px">← 返回相关异常单</RouterLink>
          <div class="quick-chips">
            <button
              v-for="chip in quickActions"
              :key="chip"
              type="button"
              class="chip-btn"
              :disabled="busy"
              @click="ask(null, chip)"
            >{{ chip }}</button>
          </div>
        </div>
        <textarea
          ref="questionInput"
          v-model="active.question"
          aria-label="问题"
          :disabled="busy"
          maxlength="2000"
          required
          placeholder="输入业务问题，例如：分析今日排产瓶颈、起草异常单 8D 报告或查询检验标准…"
          @keydown.enter.exact.prevent="ask()"
        ></textarea>
        <div class="composer-tools">
          <span class="muted" style="font-size: 12px">按 Enter 发送，Shift+Enter 换行</span>
          <UiButton variant="primary" type="submit" icon="send" :loading="busy" :disabled="!active.question.trim()" style="margin-left: auto">发送</UiButton>
        </div>
      </form>
    </section>

    <aside class="chat-sources" aria-label="来源与数据">
      <p class="nav-section-label" style="margin-bottom: 8px">来源与数据</p>
      <AssistantSources :answer="sourceTurn?.answer" :busy="busy && !sourceTurn?.error" :highlighted-citation="highlightedCitation" />
    </aside>
  </div>

  <UiDrawer v-if="drawer" :title="drawer === 'threads' ? '会话' : '来源与数据'" @close="drawer = ''">
    <div v-if="drawer === 'threads'" class="form-stack">
      <UiButton icon="plus" block @click="newChat({}, true)">新建会话</UiButton>
      <p v-if="!threads.length" class="muted" style="font-size: 12px">暂无会话</p>
      <button
        v-for="thread in threads"
        :key="thread.id"
        class="thread-btn"
        type="button"
        :class="{ active: thread.id === selectedId }"
        :title="thread.title"
        @click="selectThread(thread.id)"
      >{{ thread.title }}</button>
    </div>
    <AssistantSources v-else :answer="sourceTurn?.answer" :busy="busy && !sourceTurn?.error" :highlighted-citation="highlightedCitation" />
  </UiDrawer>
</template>

<style scoped>
.assistant-workspace { display: grid; grid-template-columns: 200px minmax(0, 1fr) 290px; gap: 12px; flex: 1; min-height: 0; }
.chat-sidebar, .chat-sources { background: var(--surface); border: 1px solid var(--line); border-radius: var(--radius); padding: 12px; overflow-y: auto; min-width: 0; }
.chat-header { padding: 10px 16px; border-bottom: 1px solid var(--line); display: flex; align-items: center; justify-content: space-between; }
.chat-title-row { display: flex; align-items: center; gap: 8px; }
.chat-header h1 { font-size: 15px; font-weight: 600; }
.drawer-button { display: none; }
.thread-btn { display: block; width: 100%; text-align: left; padding: 6px 8px; border: 0; border-radius: var(--radius-sm); background: transparent; color: var(--ink-700); cursor: pointer; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; }
.thread-btn:hover { background: var(--surface-hover); }
.thread-btn.active { background: var(--brand-soft); color: var(--brand); font-weight: 500; }
.chat-turn { display: flex; flex-direction: column; gap: 10px; max-width: 780px; width: 100%; margin: 0 auto; }
.answer-meta { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; flex-wrap: wrap; }
.answer-body { line-height: 1.7; }
.cite-link {
  display: inline-flex;
  align-items: center;
  padding: 0 4px;
  margin: 0 1px;
  border: 1px solid var(--line);
  border-radius: 3px;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}
.cite-link:hover { border-color: var(--brand); }
.tool-traces {
  margin-bottom: 10px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--bg);
  padding: 6px 10px;
}
.tool-traces-summary { cursor: pointer; font-size: 12px; font-weight: 500; color: var(--ink-700); }
.trace-list { list-style: none; padding: 6px 0 2px; margin: 6px 0 0; border-top: 1px solid var(--line); display: flex; flex-direction: column; gap: 8px; }
.trace-item { font-size: 12px; display: flex; flex-direction: column; gap: 2px; }
.trace-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--ink-900); }
.trace-args { color: var(--ink-500); font-size: 11px; word-break: break-all; }
.trace-summary { color: var(--ink-700); }
.composer-box { padding: 10px 14px; border-top: 1px solid var(--line); display: flex; flex-direction: column; gap: 8px; position: relative; }
.composer-box textarea { min-height: 54px; max-height: 140px; }
.quick-bar { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.quick-chips { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.chip-btn {
  padding: 3px 8px;
  font-size: 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--bg);
  color: var(--ink-700);
  cursor: pointer;
}
.chip-btn:hover:not(:disabled) { border-color: var(--brand); color: var(--brand); background: var(--brand-soft); }
.chip-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.composer-tools { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
@media (max-width: 1050px) {
  .assistant-workspace { grid-template-columns: minmax(0, 1fr); }
  .chat-sidebar, .chat-sources { display: none; }
  .drawer-button { display: inline-flex; }
}
</style>
