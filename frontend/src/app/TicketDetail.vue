<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { can, errorMessage, formatDate, kindLabels, post, request, upload } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import StatusBadge from '../shared/StatusBadge.vue'
import { PageHeader, UiButton, UiDrawer, UiPanel, UiTag } from '../shared/ui'

const route = useRoute()
const router = useRouter()
const id = computed(() => route.params.id)
const base = computed(() => '/quality/tickets/' + id.value)
const { data: ticket, loading, error, load } = useLoad(null, () => request(base.value))
const { data: options, load: loadOptions } = useLoad({}, () => request('/quality/options'))
const { data: files, loading: filesLoading, error: fileError, load: loadFiles } = useLoad([], () => request(base.value + '/files'))
const { data: docs, loading: docsLoading, error: docsError, load: loadDocs } = useLoad([], () => request(base.value + '/documents'))
const { data: availableDocs, load: loadAvailableDocs } = useLoad([], () => request('/documents'))

const stages = [
  ['WAITING_ACCEPTANCE', '品质接单'],
  ['CONFIRMATION', '异常确认'],
  ['RESPONSIBILITY', '异常责任划分'],
  ['IMPROVEMENT', '异常改善'],
  ['ARCHIVE_REVIEW', '结案归档']
]
const currentStage = computed(() =>
  stages.findIndex(([stage]) => stage === ({ SUPPLEMENT: 'CONFIRMATION', CLOSED: 'ARCHIVE_REVIEW' }[ticket.value?.status] || ticket.value?.status))
)

const actions = {
  CREATE: '提交异常', SUBMIT: '提交异常', ACCEPT: '接单', REQUEST_SUPPLEMENT: '要求补充资料',
  REQUIRE_SUPPLEMENT: '要求补充资料', RESUBMIT: '提交补充资料', REASSIGN: '改派',
  TRANSFER: '转交其他负责人', SAVE_DRAFT: '暂存', RETURN_PREVIOUS: '退回上一阶段',
  CONFIRM: '保存并推进', ASSIGN_RESPONSIBILITY: '保存并推进',
  EDIT_FEEDBACK: '修改反馈资料', OUTSIDE_RESPONSIBILITY: '判定非本公司责任',
  SUBMIT_ARCHIVE: '保存并推进', CLOSE: '确认结案', ADD_MEASURE: '新增改善措施', CREATE_MEASURE: '新增改善措施',
  BACK_TO_CONFIRMATION: '退回上一阶段', BACK_TO_RESPONSIBILITY: '退回上一阶段', BACK_TO_IMPROVEMENT: '退回上一阶段',
  COMPLETE: '提交完成证据', VERIFY: '验证通过', REJECT: '退回改善',
  MEASURE_COMPLETE: '提交完成证据', MEASURE_VERIFY: '验证通过', MEASURE_REJECT: '退回改善',
  PUBLISH_CASE: '发布知识案例', UNPUBLISH_CASE: '撤回知识案例',
  NOTIFY_IMPROVEMENT: '发送改善催办通知'
}

const timingExpanded = ref(false)
const timingRefreshing = ref(false)
const notifyBusy = ref(false)
const notifyMsg = ref('')

const hasPendingMeasures = computed(() =>
  Array.isArray(ticket.value?.measures) && ticket.value.measures.some(m => m.status !== 'VERIFIED')
)

async function sendImprovementReminder() {
  notifyBusy.value = true
  notifyMsg.value = ''
  try {
    const res = await post(base.value + '/notify-improvement')
    notifyMsg.value = res?.message || '已发送站内催办提醒'
    await load()
  } catch (e) {
    notifyMsg.value = errorMessage(e)
  } finally {
    notifyBusy.value = false
  }
}
const timingRows = computed(() => {
  if (Array.isArray(ticket.value?.timings) && ticket.value.timings.length) return ticket.value.timings
  return stages.map(([code, label]) => ({
    stage: code,
    stageLabel: label,
    startedAt: null,
    deadlineAt: null,
    completedAt: null,
    status: 'NORMAL',
    statusLabel: '正常'
  }))
})
const nearestTiming = computed(() => {
  const active = timingRows.value.filter(r => !r.completedAt && r.deadlineAt)
  if (active.length) {
    return [...active].sort((a, b) => new Date(a.deadlineAt) - new Date(b.deadlineAt))[0]
  }
  return timingRows.value[Math.max(0, currentStage.value)] || timingRows.value[0]
})
function timingTone(status) {
  return { NORMAL: 'blue', NEAR: 'amber', OVERDUE: 'red', ON_TIME: 'green' }[status] || 'default'
}
function timingLabel(row) {
  return row.statusLabel || { NORMAL: '正常', NEAR: '临近', OVERDUE: '已超时', ON_TIME: '按时完成' }[row.status] || '正常'
}
async function refreshTiming() {
  timingRefreshing.value = true
  try {
    await load()
    message.value = '流程时效已刷新。'
  } catch (e) {
    failure.value = errorMessage(e)
  } finally {
    timingRefreshing.value = false
  }
}

const action = ref('')
const measureTarget = ref(null)
const form = reactive({
  note: '', assigneeId: null, description: '',
  containment: '', rootCause: '', responsibility: '', caseSummary: '',
  responsibleId: null, dueDate: '', evidence: '',
  containmentOwnerId: null, containmentDueDate: '',
  lossAmount: '', compilerName: '', reviewerName: '',
  containments: [],
  responsibilities: []
})
const busy = ref(false)
const message = ref('')
const warning = ref('')
const failure = ref('')
const optionFailure = ref('')
const fileInput = ref(null)
const versionId = ref(null)
const attachAllowed = computed(() => ticket.value?.canAttach)
const linkAllowed = computed(() => ticket.value?.canLink && can('docs.read'))

const respTypes = ['直接', '管理', '检验']
const departments = ['生产部', '品质部', '技术部', '其它']

watch(id, () => {
  message.value = route.query.created ? '异常单已提交。' : route.query.updated ? '反馈资料已保存。' : ''
  warning.value = route.query.attachmentError ? '以下附件上传失败，可在附件区重试：' + route.query.attachmentError : ''
  failure.value = ''
  refresh()
}, { immediate: true })

async function refresh() {
  await Promise.all([load(), loadFiles(), loadDocs()])
  if (linkAllowed.value) await loadAvailableDocs()
}

function addContainmentRow() {
  if (form.containments.length < 50) {
    form.containments.push({ content: '', ownerId: null, dueDate: '' })
  }
}

function addResponsibilityRow() {
  if (form.responsibilities.length < 50) {
    form.responsibilities.push({ respType: '直接', department: '生产部', workshop: '', position: '', person: '' })
  }
}

function openAction(next, measure = null) {
  if (next === 'EDIT_FEEDBACK') {
    router.push('/app/quality/' + id.value + '/edit')
    return
  }
  measureTarget.value = measure
  Object.assign(form, {
    note: '', assigneeId: null, description: '',
    containment: ticket.value.containment || '', rootCause: ticket.value.rootCause || '',
    responsibility: ticket.value.responsibility || '', caseSummary: ticket.value.caseSummary || '',
    responsibleId: null, dueDate: '', evidence: '',
    containmentOwnerId: ticket.value.containmentOwnerId || null,
    containmentDueDate: ticket.value.containmentDueDate || '',
    lossAmount: ticket.value.lossAmount ?? '',
    compilerName: ticket.value.compilerName || '',
    reviewerName: ticket.value.reviewerName || '',
    containments: Array.isArray(ticket.value.containments) && ticket.value.containments.length
      ? ticket.value.containments.map(c => ({ ...c }))
      : [{ content: ticket.value.containment || '', ownerId: ticket.value.containmentOwnerId || null, dueDate: ticket.value.containmentDueDate || '' }],
    responsibilities: Array.isArray(ticket.value.responsibilities) && ticket.value.responsibilities.length
      ? ticket.value.responsibilities.map(r => ({ ...r }))
      : [{ respType: '直接', department: '生产部', workshop: '', position: '', person: '' }]
  })
  failure.value = ''
  optionFailure.value = ''
  action.value = next
  if (['REASSIGN', 'TRANSFER', 'ADD_MEASURE', 'CONFIRM', 'SAVE_DRAFT'].includes(next)) {
    loadOptions().then(result => { if (!result) optionFailure.value = '无法加载人员列表，请关闭后重试。' })
  }
}

function closeAction() { if (!busy.value) action.value = '' }

async function submitAction() {
  const chosen = action.value
  busy.value = true
  failure.value = ''
  try {
    if (chosen === 'ADD_MEASURE') {
      await post(base.value + '/measures', { description: form.description, responsibleId: form.responsibleId, dueDate: form.dueDate })
    } else if (measureTarget.value) {
      await post(base.value + '/measures/' + measureTarget.value.id + '/actions', { action: chosen, evidence: form.evidence, note: form.note })
    } else {
      const payload = { action: chosen, note: form.note }
      if (chosen === 'REASSIGN' || chosen === 'TRANSFER') {
        payload.assigneeId = form.assigneeId
      } else if (chosen === 'CONFIRM' || (chosen === 'SAVE_DRAFT' && ticket.value.status === 'CONFIRMATION')) {
        payload.containments = form.containments.filter(c => c.content?.trim())
        payload.containment = payload.containments.map(c => c.content).join('\n')
        payload.containmentOwnerId = payload.containments[0]?.ownerId || null
        payload.containmentDueDate = payload.containments[0]?.dueDate || null
      } else if (chosen === 'ASSIGN_RESPONSIBILITY' || (chosen === 'SAVE_DRAFT' && ticket.value.status === 'RESPONSIBILITY')) {
        payload.responsibilities = form.responsibilities
        payload.responsibility = form.responsibility || form.responsibilities.map(r => `${r.respType}责任-${r.department}${r.workshop ? '/' + r.workshop : ''}${r.person ? '：' + r.person : ''}`).join('\n')
        payload.compilerName = form.compilerName || null
        payload.reviewerName = form.reviewerName || null
        payload.lossAmount = form.lossAmount === '' ? null : form.lossAmount
      } else if (chosen === 'SUBMIT_ARCHIVE') {
        payload.rootCause = form.rootCause
      } else if (chosen === 'PUBLISH_CASE') {
        payload.caseSummary = form.caseSummary
      }
      const receipt = await post(base.value + '/actions', payload)
      if (receipt?.visible === false) {
        action.value = ''
        await router.push({ path: '/app/quality', query: { reassigned: 'true' } })
        return
      }
    }
    action.value = ''
    warning.value = ''
    message.value = (actions[chosen] || chosen) + '成功。'
    await refresh()
  } catch (problem) { failure.value = errorMessage(problem) }
  finally { busy.value = false }
}

async function addFile() {
  const file = fileInput.value?.files[0]
  if (!file) return
  busy.value = true
  failure.value = ''
  try {
    await upload(base.value + '/files', file)
    fileInput.value.value = ''
    warning.value = ''
    message.value = '附件已上传。'
    await loadFiles()
  } catch (problem) { failure.value = errorMessage(problem) }
  finally { busy.value = false }
}

async function linkVersion() {
  if (!versionId.value) return
  busy.value = true
  failure.value = ''
  try {
    await post(base.value + '/documents', { versionId: versionId.value })
    versionId.value = null
    message.value = '已关联资料版本。'
    await loadDocs()
  } catch (problem) { failure.value = errorMessage(problem) }
  finally { busy.value = false }
}

function ask() {
  router.push({ path: '/app/assistant', query: { ticketId: id.value, mode: 'KNOWLEDGE',
    question: '针对这张异常单，有哪些相关的现行检验标准或相似结案案例？' } })
}

function askRootCause8D() {
  const refNo = ticket.value?.number || ('#' + id.value)
  router.push({
    path: '/app/assistant',
    query: {
      prompt: `请对异常单 ${refNo} 做根因分析并起草 8D 报告`,
      context: `ticket:${id.value}`,
      ticketId: id.value
    }
  })
}

const headerDesc = computed(() => {
  if (!ticket.value) return ''
  const parts = [ticket.value.number || '待编号']
  if (ticket.value.ledgerNumber) parts.push('台账 ' + ticket.value.ledgerNumber)
  parts.push(kindLabels[ticket.value.kind] || ticket.value.kind)
  if (ticket.value.previousNumbers?.length) parts.push('原编号: ' + ticket.value.previousNumbers.join(', '))
  return parts.join(' · ')
})
</script>

<template>
  <LoadState :loading="loading && !ticket" :error="error" @retry="refresh">
    <template v-if="ticket">
      <PageHeader :title="ticket.title" :description="headerDesc">
        <template #before><RouterLink to="/app/quality" style="font-size: 12px">← 返回异常反馈</RouterLink></template>
        <UiButton v-if="can('docs.read') || can('quality.read')" icon="sparkles" @click="askRootCause8D">AI 根因分析与 8D 草稿</UiButton>
        <UiButton v-if="can('docs.read') || can('quality.read')" icon="sparkles" @click="ask">查标准与案例</UiButton>
        <UiButton v-if="can('quality.export')" icon="download" :href="'/api' + base + '/export.xlsx'">导出 Excel</UiButton>
      </PageHeader>
      <p v-if="message" class="notice ok" role="status">{{ message }}</p>
      <p v-if="warning" class="notice warn" role="status">{{ warning }}</p>
      <p v-if="failure && !action" class="notice danger" role="alert">{{ failure }}</p>

      <UiPanel title="流程时效">
        <template #actions>
          <UiButton size="sm" :loading="timingRefreshing" @click="refreshTiming">刷新时效</UiButton>
          <UiButton size="sm" variant="ghost" @click="timingExpanded = !timingExpanded">{{ timingExpanded ? '收起' : '展开全部阶段' }}</UiButton>
        </template>
        <div v-if="!timingExpanded && nearestTiming" class="kv-row" style="padding: 0; border: 0">
          <div style="display: flex; align-items: center; gap: 10px; flex-wrap: wrap">
            <strong>{{ nearestTiming.stageLabel }}</strong>
            <span class="muted num" style="font-size: 12px">截止 {{ nearestTiming.deadlineAt ? formatDate(nearestTiming.deadlineAt, true) : '—' }}</span>
          </div>
          <UiTag :tone="timingTone(nearestTiming.status)">{{ timingLabel(nearestTiming) }}</UiTag>
        </div>
        <div v-else class="timing-table-wrap">
          <table class="timing-table">
            <thead>
              <tr><th>阶段</th><th>开始</th><th>截止</th><th>完成</th><th>状态</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in timingRows" :key="row.stage">
                <td>{{ row.stageLabel }}</td>
                <td class="num">{{ row.startedAt ? formatDate(row.startedAt, true) : '—' }}</td>
                <td class="num">{{ row.deadlineAt ? formatDate(row.deadlineAt, true) : '—' }}</td>
                <td class="num">{{ row.completedAt ? formatDate(row.completedAt, true) : '—' }}</td>
                <td><UiTag :tone="timingTone(row.status)">{{ timingLabel(row) }}</UiTag></td>
              </tr>
            </tbody>
          </table>
        </div>
      </UiPanel>

      <UiPanel title="处理进度">
        <template #actions><StatusBadge :value="ticket.status" /></template>
        <div class="form-stack">
          <ol class="step-bar" aria-label="处理阶段">
            <li v-for="([step, label], index) in stages" :key="step"
              :class="{ current: ticket.status !== 'CLOSED' && currentStage === index, done: (currentStage > index || ticket.status === 'CLOSED') && !(ticket.archiveRoute === 'OUTSIDE_RESPONSIBILITY' && [2, 3].includes(index)) }"
              :aria-current="ticket.status !== 'CLOSED' && currentStage === index ? 'step' : undefined">
              <span class="step-num num">{{ index + 1 }}</span>{{ label }}
            </li>
          </ol>
          <div v-if="ticket.actions?.length" class="action-row">
            <UiButton v-for="(item, index) in ticket.actions.filter(item => item !== 'RESUBMIT' && (item !== 'CLOSE' || ticket.status !== 'IMPROVEMENT'))"
              :key="item" :variant="index === 0 ? 'primary' : 'secondary'" @click="openAction(item)">
              {{ item === 'EDIT_FEEDBACK' && ticket.status === 'SUPPLEMENT' ? '补充反馈资料' : actions[item] || item }}
            </UiButton>
          </div>
          <p v-if="ticket.status === 'SUPPLEMENT'" class="notice warn" style="white-space: pre-wrap">{{ ticket.events.findLast(event => event.action === 'REQUEST_SUPPLEMENT')?.note }}</p>
          <p v-if="ticket.archiveRoute === 'OUTSIDE_RESPONSIBILITY'" class="notice" style="white-space: pre-wrap">非本公司责任 · {{ ticket.events.findLast(event => event.action === 'OUTSIDE_RESPONSIBILITY')?.note }}</p>
          <p v-else-if="ticket.status === 'ARCHIVE_REVIEW'" class="muted" style="font-size: 12px">请核对反馈、责任划分和改善记录，再确认结案。</p>
        </div>
      </UiPanel>

      <div class="split-grid">
        <div class="form-stack">
          <UiPanel title="异常反馈单">
            <div class="form-stack">
              <dl class="detail-grid">
                <div class="detail-item"><dt>反馈单号</dt><dd class="mono">{{ ticket.number || '待编号' }}</dd></div>
                <div v-if="ticket.ledgerNumber" class="detail-item"><dt>台账编号</dt><dd class="mono">{{ ticket.ledgerNumber }}</dd></div>
                <div v-if="ticket.previousNumbers?.length" class="detail-item"><dt>历史编号</dt><dd class="mono">{{ ticket.previousNumbers.join('、') }}</dd></div>
                <div v-if="!ticket.problems?.length" class="detail-item"><dt>异常分类</dt><dd>{{ ticket.categoryLabel || '—' }}</dd></div>
                <div class="detail-item"><dt>严重度</dt><dd>{{ ticket.severityLabel || '—' }}</dd></div>
                <div class="detail-item"><dt>提交人</dt><dd>{{ ticket.reporterName || '—' }}</dd></div>
                <div class="detail-item"><dt>品质接收人</dt><dd>{{ ticket.assigneeName || '—' }}</dd></div>
                <div v-if="ticket.kind === 'COMPLAINT'" class="detail-item"><dt>客户代码</dt><dd>{{ ticket.customer || '—' }}</dd></div>
                <div v-else class="detail-item"><dt>发现地点</dt><dd>{{ ticket.discoveryLocation || ticket.workshopLabel || '—' }}</dd></div>
                <div v-if="ticket.customerContact" class="detail-item"><dt>客户反馈人</dt><dd>{{ ticket.customerContact }}</dd></div>
                <div v-if="ticket.feedbackChannel" class="detail-item"><dt>反馈渠道</dt><dd>{{ ticket.feedbackChannel }}{{ ticket.channelOther ? '（' + ticket.channelOther + '）' : '' }}</dd></div>
                <div v-if="ticket.exceptionSource" class="detail-item"><dt>异常来源</dt><dd>{{ ticket.exceptionSource }}{{ ticket.sourceOther ? '（' + ticket.sourceOther + '）' : '' }}</dd></div>
                <div v-if="ticket.occurredOn" class="detail-item"><dt>{{ ticket.kind === 'COMPLAINT' ? '反馈日期' : '发生日期' }}</dt><dd class="num">{{ formatDate(ticket.occurredOn) }} {{ ticket.occurredTime || '' }}</dd></div>
                <div class="detail-item"><dt>提交时间</dt><dd class="num">{{ formatDate(ticket.createdAt, true) }}</dd></div>
                <div v-if="ticket.productType" class="detail-item"><dt>产品类型</dt><dd>{{ ticket.productType }}</dd></div>
                <div class="detail-item"><dt>产品编号</dt><dd class="mono">{{ ticket.productCode || '—' }}</dd></div>
                <div v-if="ticket.specification" class="detail-item"><dt>规格型号</dt><dd>{{ ticket.specification }}</dd></div>
                <div class="detail-item"><dt>订单编号</dt><dd class="mono">{{ ticket.orderCode || '—' }}</dd></div>
                <div class="detail-item"><dt>生产工单</dt><dd class="mono">{{ ticket.workOrderCode || '—' }}</dd></div>
                <div class="detail-item"><dt>批次编号</dt><dd class="mono">{{ ticket.batchCode || '—' }}</dd></div>
                <div v-if="ticket.inspectionQuantity != null" class="detail-item"><dt>{{ ticket.kind === 'COMPLAINT' ? '订单数量' : '检验数量' }}</dt><dd class="num">{{ ticket.inspectionQuantity }}</dd></div>
                <div v-if="ticket.defectiveQuantity != null" class="detail-item"><dt>{{ ticket.kind === 'COMPLAINT' ? '异常数量' : '不良数量' }}</dt><dd class="num">{{ ticket.defectiveQuantity }}</dd></div>
                <div v-if="ticket.defectRate != null" class="detail-item"><dt>本单{{ ticket.kind === 'COMPLAINT' ? '异常' : '不良' }}率</dt><dd class="num">{{ ticket.defectRate.toFixed(2) }}%</dd></div>
              </dl>
              <div v-if="ticket.problems?.length" class="form-stack">
                <h3 class="subhead">问题记录</h3>
                <div v-for="problem in ticket.problems" :key="problem.position" class="subcard">
                  <strong>问题 {{ problem.position }}</strong>
                  <p class="muted" style="font-size: 12px">{{ problem.categoryLabels.map((label, index) => problem.categories[index] === 'OTHER' && problem.otherCategory ? label + '（' + problem.otherCategory + '）' : label).join('、') }}</p>
                  <p style="white-space: pre-wrap">{{ problem.description }}</p>
                </div>
              </div>
              <div v-else><h3 class="subhead">问题描述</h3><p style="white-space: pre-wrap">{{ ticket.description }}</p></div>
              <div v-if="ticket.caseSummary"><h3 class="subhead">知识案例</h3><p style="white-space: pre-wrap">{{ ticket.caseSummary }}</p></div>
            </div>
          </UiPanel>

          <UiPanel v-if="ticket.containment || ticket.containments?.length || ticket.responsibility || ticket.responsibilities?.length" title="异常确认与责任划分">
            <div class="form-stack">
              <div v-if="ticket.containments?.length">
                <h3 class="subhead">临时处理措施</h3>
                <div class="form-stack">
                  <div v-for="(item, idx) in ticket.containments" :key="idx" class="subcard">
                    <p style="white-space: pre-wrap">{{ item.content }}</p>
                    <p class="muted num" style="font-size: 12px">{{ item.ownerName || '未指定负责人' }} · 计划 {{ item.dueDate ? formatDate(item.dueDate) : '—' }}</p>
                  </div>
                </div>
              </div>
              <div v-else-if="ticket.containment">
                <h3 class="subhead">临时措施</h3>
                <p style="white-space: pre-wrap">{{ ticket.containment }}</p>
                <p v-if="ticket.containmentOwnerName" class="muted" style="font-size: 12px">{{ ticket.containmentOwnerName }} · 计划 {{ formatDate(ticket.containmentDueDate) }}</p>
              </div>

              <div v-if="ticket.responsibilities?.length">
                <h3 class="subhead">责任判定记录</h3>
                <div class="form-stack">
                  <div v-for="(item, idx) in ticket.responsibilities" :key="idx" class="subcard">
                    <strong>{{ item.respType }}责任 · {{ item.department }}</strong>
                    <p class="muted" style="font-size: 12px">车间: {{ item.workshop || '—' }} · 岗位: {{ item.position || '—' }} · 责任人: {{ item.person || '—' }}</p>
                  </div>
                </div>
                <p v-if="ticket.compilerName || ticket.reviewerName" class="muted" style="font-size: 12px; margin-top: 6px">
                  编制人: {{ ticket.compilerName || '—' }} · 审核人: {{ ticket.reviewerName || '—' }}
                </p>
                <p v-if="ticket.lossAmount != null" class="muted num" style="font-size: 12px">直接经济损失 {{ ticket.lossAmount.toFixed(2) }} 元</p>
              </div>
              <div v-else-if="ticket.responsibility">
                <h3 class="subhead">责任划分</h3>
                <p style="white-space: pre-wrap">{{ ticket.responsibility }}</p>
                <p v-if="ticket.lossAmount != null" class="muted num" style="font-size: 12px">直接经济损失 {{ ticket.lossAmount.toFixed(2) }} 元</p>
              </div>
            </div>
          </UiPanel>

          <UiPanel title="异常改善">
            <template #actions>
              <div class="action-row">
                <UiButton
                  v-if="hasPendingMeasures && ticket.status !== 'CLOSED' && can('quality.process')"
                  size="sm"
                  variant="secondary"
                  icon="bell"
                  :loading="notifyBusy"
                  @click="sendImprovementReminder"
                >催办未确认负责人</UiButton>
                <UiButton v-if="ticket.canAddMeasure" size="sm" icon="plus" @click="openAction('ADD_MEASURE')">新增措施</UiButton>
              </div>
            </template>
            <div class="form-stack">
              <p v-if="notifyMsg" class="notice ok" role="status">{{ notifyMsg }}</p>
              <div v-if="ticket.rootCause"><h3 class="subhead">原因分析</h3><p style="white-space: pre-wrap">{{ ticket.rootCause }}</p></div>
              <LoadState :empty="!ticket.measures?.length" title="暂无改善措施" compact>
                <div class="form-stack">
                  <div v-for="measure in ticket.measures" :key="measure.id" class="subcard">
                    <div class="kv-row" style="padding: 0; border: 0; align-items: flex-start">
                      <div>
                        <strong>{{ measure.description }}</strong>
                        <div class="muted num" style="font-size: 12px">{{ measure.responsibleName }} · 截止 {{ formatDate(measure.dueDate) }}</div>
                      </div>
                      <StatusBadge :value="measure.status" />
                    </div>
                    <p v-if="measure.evidence" style="white-space: pre-wrap; font-size: 12px">完成证据：{{ measure.evidence }}</p>
                    <p v-if="measure.reviewNote" style="white-space: pre-wrap; font-size: 12px">复核说明：{{ measure.reviewNote }}</p>
                    <p v-if="measure.verifiedByName" class="muted num" style="font-size: 12px">复核人 {{ measure.verifiedByName }} · {{ formatDate(measure.verifiedAt, true) }}</p>
                    <div v-if="measure.actions?.length" class="action-row">
                      <UiButton v-for="item in measure.actions" :key="item" size="sm" @click="openAction(item, measure)">{{ actions[item] || item }}</UiButton>
                    </div>
                  </div>
                </div>
              </LoadState>
            </div>
          </UiPanel>
        </div>

        <div class="form-stack">
          <UiPanel title="工单附件">
            <div class="form-stack">
              <LoadState :loading="filesLoading" :error="fileError" :empty="!files.length" title="暂无附件" compact @retry="loadFiles">
                <div class="kv-list">
                  <div v-for="file in files" :key="file.id" class="kv-row">
                    <a :href="'/api/files/' + file.id + '/download'">{{ file.filename }}</a>
                    <span class="muted num" style="font-size: 12px">{{ formatDate(file.createdAt) }}</span>
                  </div>
                </div>
              </LoadState>
              <form v-if="attachAllowed" class="inline-form" @submit.prevent="addFile">
                <input ref="fileInput" type="file" required />
                <UiButton type="submit" icon="upload" :loading="busy">上传</UiButton>
              </form>
            </div>
          </UiPanel>

          <UiPanel title="引用资料">
            <div class="form-stack">
              <LoadState :loading="docsLoading" :error="docsError" :empty="!docs.length" title="暂无引用资料" compact @retry="loadDocs">
                <div class="kv-list">
                  <div v-for="doc in docs" :key="doc.versionId" class="kv-row">
                    <a :href="'/api/document-versions/' + doc.versionId + '/download'">{{ doc.title }}</a>
                    <span class="muted mono">{{ doc.code }} · V{{ doc.version }}</span>
                  </div>
                </div>
              </LoadState>
              <form v-if="linkAllowed" class="inline-form" @submit.prevent="linkVersion">
                <select v-model="versionId" required>
                  <option :value="null" disabled>选择生效资料版本</option>
                  <option v-for="doc in availableDocs" :key="doc.versionId" :value="doc.versionId">{{ doc.title }} · V{{ doc.version }}</option>
                </select>
                <UiButton type="submit" icon="link" :loading="busy">关联</UiButton>
              </form>
            </div>
          </UiPanel>

          <UiPanel title="处理记录">
            <LoadState :empty="!ticket.events?.length" title="暂无处理记录" compact>
              <ol class="timeline">
                <li v-for="event in ticket.events" :key="event.id" class="timeline-item">
                  <div class="timeline-head">
                    <strong>{{ actions[event.action] || event.action }}</strong>
                    <span class="muted num">{{ event.actorName }} · {{ formatDate(event.createdAt, true) }}</span>
                  </div>
                  <p v-if="event.note" style="white-space: pre-wrap; font-size: 12px">{{ event.note }}</p>
                </li>
              </ol>
            </LoadState>
          </UiPanel>
        </div>
      </div>
    </template>
  </LoadState>

  <UiDrawer v-if="action" :title="actions[action] || action" @close="closeAction">
    <form id="ticket-action-form" class="form-stack" @submit.prevent="submitAction">
      <label v-if="action === 'REASSIGN' || action === 'TRANSFER'" class="ui-field"><span class="ui-field-label">新的品质接收人</span>
        <select v-model="form.assigneeId" required><option :value="null" disabled>选择人员</option><option v-for="user in (options.assignees || []).filter(item => item.id !== ticket.assigneeId)" :key="user.id" :value="user.id">{{ user.displayName }}</option></select>
      </label>

      <label v-if="action === 'ADD_MEASURE'" class="ui-field"><span class="ui-field-label">措施说明</span><textarea v-model.trim="form.description" maxlength="4000" required></textarea></label>

      <template v-if="action === 'CONFIRM' || (action === 'SAVE_DRAFT' && ticket.status === 'CONFIRMATION')">
        <div class="kv-row" style="padding: 0; border: 0">
          <span class="ui-field-label">临时处理措施（{{ form.containments.length }}/50）</span>
          <UiButton size="sm" icon="plus" :disabled="form.containments.length >= 50" @click="addContainmentRow">添加措施</UiButton>
        </div>
        <div v-for="(item, idx) in form.containments" :key="idx" class="subcard">
          <label class="ui-field"><span class="ui-field-label">措施内容 {{ idx + 1 }}</span><textarea v-model.trim="item.content" maxlength="2000" required></textarea></label>
          <label class="ui-field"><span class="ui-field-label">负责人</span>
            <select v-model="item.ownerId"><option :value="null">选择人员</option><option v-for="user in options.users" :key="user.id" :value="user.id">{{ user.displayName }}</option></select>
          </label>
          <label class="ui-field"><span class="ui-field-label">计划完成日期</span><input v-model="item.dueDate" type="date" /></label>
          <UiButton v-if="form.containments.length > 1" size="sm" variant="ghost" @click="form.containments.splice(idx, 1)">删除</UiButton>
        </div>
      </template>

      <template v-if="action === 'ASSIGN_RESPONSIBILITY' || (action === 'SAVE_DRAFT' && ticket.status === 'RESPONSIBILITY')">
        <div class="kv-row" style="padding: 0; border: 0">
          <span class="ui-field-label">责任判定记录（{{ form.responsibilities.length }}/50）</span>
          <UiButton size="sm" icon="plus" :disabled="form.responsibilities.length >= 50" @click="addResponsibilityRow">添加责任</UiButton>
        </div>
        <div v-for="(item, idx) in form.responsibilities" :key="idx" class="subcard">
          <div class="form-grid">
            <label class="ui-field"><span class="ui-field-label">责任类型</span>
              <select v-model="item.respType"><option v-for="t in respTypes" :key="t" :value="t">{{ t }}</option></select>
            </label>
            <label class="ui-field"><span class="ui-field-label">责任部门</span>
              <select v-model="item.department"><option v-for="d in departments" :key="d" :value="d">{{ d }}</option></select>
            </label>
            <label class="ui-field"><span class="ui-field-label">车间</span><input v-model.trim="item.workshop" maxlength="60" /></label>
            <label class="ui-field"><span class="ui-field-label">岗位</span><input v-model.trim="item.position" maxlength="60" /></label>
            <label class="ui-field form-span-full"><span class="ui-field-label">责任人</span><input v-model.trim="item.person" maxlength="60" /></label>
          </div>
          <UiButton v-if="form.responsibilities.length > 1" size="sm" variant="ghost" @click="form.responsibilities.splice(idx, 1)">删除</UiButton>
        </div>
        <div class="form-grid">
          <label class="ui-field"><span class="ui-field-label">编制人</span><input v-model.trim="form.compilerName" maxlength="60" /></label>
          <label class="ui-field"><span class="ui-field-label">审核人</span><input v-model.trim="form.reviewerName" maxlength="60" /></label>
        </div>
        <label class="ui-field"><span class="ui-field-label">直接经济损失（元）</span><input v-model.number="form.lossAmount" type="number" min="0" max="999999999999.99" step="0.01" /></label>
      </template>

      <label v-if="action === 'SUBMIT_ARCHIVE'" class="ui-field"><span class="ui-field-label">原因分析</span><textarea v-model.trim="form.rootCause" maxlength="4000" required></textarea></label>
      <template v-if="action === 'ADD_MEASURE'">
        <label class="ui-field"><span class="ui-field-label">措施负责人</span><select v-model="form.responsibleId" required><option :value="null" disabled>选择人员</option><option v-for="user in options.users" :key="user.id" :value="user.id">{{ user.displayName }}</option></select></label>
        <label class="ui-field"><span class="ui-field-label">截止日期</span><input v-model="form.dueDate" type="date" required /></label>
      </template>
      <label v-if="action === 'COMPLETE'" class="ui-field"><span class="ui-field-label">完成证据</span><textarea v-model.trim="form.evidence" maxlength="4000" placeholder="描述结果，可填写相关工单附件名称" required></textarea></label>
      <label v-if="action === 'PUBLISH_CASE'" class="ui-field"><span class="ui-field-label">经审核的案例摘要</span><textarea v-model.trim="form.caseSummary" maxlength="4000" placeholder="概述问题、原因和经验证的改善措施" required></textarea></label>
      <label v-if="!['ADD_MEASURE','PUBLISH_CASE','COMPLETE','SAVE_DRAFT'].includes(action)" class="ui-field">
        <span class="ui-field-label">{{ action === 'SUBMIT_ARCHIVE' && !ticket.measures?.length ? '无需改善措施的原因' : '操作说明' }}</span>
        <textarea v-model.trim="form.note" maxlength="2000" :required="['REQUEST_SUPPLEMENT', 'REQUIRE_SUPPLEMENT', 'REASSIGN', 'TRANSFER', 'RETURN_PREVIOUS', 'REJECT', 'OUTSIDE_RESPONSIBILITY'].includes(action) || action === 'SUBMIT_ARCHIVE' && !ticket.measures?.length"></textarea>
      </label>
      <p v-if="optionFailure || failure" class="notice danger" role="alert">{{ optionFailure || failure }}</p>
    </form>
    <template #footer>
      <UiButton :disabled="busy" @click="closeAction">取消</UiButton>
      <UiButton variant="primary" type="submit" form="ticket-action-form" :loading="busy">{{ busy ? '保存中…' : '确认' }}</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.step-bar { list-style: none; padding: 0; margin: 0; display: flex; flex-wrap: wrap; gap: 8px; }
.step-bar li { display: inline-flex; align-items: center; gap: 6px; padding: 5px 10px; border-radius: var(--radius-sm); border: 1px solid var(--line); font-size: 12px; color: var(--ink-500); background: var(--bg); }
.step-bar li.current { border-color: var(--brand); color: var(--brand); background: var(--brand-soft); font-weight: 600; }
.step-bar li.done { border-color: var(--ok-line); color: var(--ok); background: var(--ok-bg); }
.step-num { font-weight: 600; }
.subhead { font-size: 12px; font-weight: 600; color: var(--ink-600); margin-bottom: 4px; }
.subcard { padding: 10px 12px; border: 1px solid var(--line); border-radius: var(--radius-sm); display: flex; flex-direction: column; gap: 6px; }
.inline-form { display: flex; gap: 8px; align-items: center; }
.inline-form > :first-child { flex: 1; min-width: 0; }
.timing-table-wrap { overflow-x: auto; }
.timing-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.timing-table th, .timing-table td { text-align: left; padding: 6px 8px; border-bottom: 1px solid var(--line); }
.timing-table th { color: var(--ink-500); font-weight: 600; }
</style>
