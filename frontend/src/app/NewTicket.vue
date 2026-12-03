<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { can, errorMessage, formatDate, kindLabels, post, put, request, upload } from '../shared/api'
import { useLoad } from '../shared/useLoad'
import LoadState from '../shared/LoadState.vue'
import { PageHeader, UiButton, UiPanel } from '../shared/ui'
import ResourcePicker from './ResourcePicker.vue'

const router = useRouter()
const route = useRoute()
const editId = route.params.id
const draftKey = editId ? `peraon:ticket-draft:${editId}` : 'peraon:ticket-draft:new'
const original = ref(null)

const kinds = computed(() => [
  ...(can('quality.report.complaint') ? ['COMPLAINT'] : []),
  ...(can('quality.report.internal') ? ['INTERNAL'] : [])
])

const feedbackChannels = ['电话', '邮件', '微信', '书面', '退货', '现场服务', '其他']
const discoveryLocations = [
  '一楼储气罐车间', '一楼抛丸车间', '二楼整机车间',
  '二楼喷塑车间', '三楼泵头车间', '三楼电机车间'
]
const exceptionSources = ['车间自检', '品质巡检', '客户反馈', '其他']
const productTypes = [
  { code: 'BT', label: '泵头 (BT)' },
  { code: 'ZJ', label: '整机 (ZJ)' },
  { code: 'DJ', label: '电机 (DJ)' },
  { code: 'CQG', label: '储气罐 (CQG)' },
  { code: 'LGJ', label: '螺杆机 (LGJ)' }
]

const form = reactive({
  kind: kinds.value[0] || '',
  title: '',
  severityCode: '',
  workshopCode: '',
  assigneeId: null,
  customer: '',
  customerContact: '',
  feedbackChannel: '',
  channelOther: '',
  occurredOn: formatDate(new Date().toISOString()),
  occurredTime: '',
  discoveryLocation: '',
  exceptionSource: '',
  sourceOther: '',
  productType: '',
  specification: '',
  inspectionQuantity: '',
  defectiveQuantity: '',
  productRefId: null,
  orderRefId: null,
  workOrderRefId: null,
  batchRefId: null,
  productCode: '',
  orderCode: '',
  workOrderCode: '',
  batchCode: ''
})

let problemKey = 0
const problem = (row = {}) => ({
  key: ++problemKey,
  categories: row.categories || [],
  description: row.description || '',
  otherCategory: row.otherCategory || ''
})
const problems = ref([problem()])

const complaint = computed(() => form.kind === 'COMPLAINT')
const defectRate = computed(() =>
  form.inspectionQuantity > 0 &&
  form.defectiveQuantity !== '' &&
  form.defectiveQuantity >= 0 &&
  form.defectiveQuantity <= form.inspectionQuantity
    ? (form.defectiveQuantity / form.inspectionQuantity * 100).toFixed(2) + '%'
    : ''
)
const totalProblemChars = computed(() =>
  problems.value.reduce((sum, row) => sum + (row.description?.length || 0), 0)
)
const back = editId ? '/app/quality/' + editId : '/app/quality'
const title = computed(() =>
  original.value?.status === 'SUPPLEMENT' ? '补充反馈资料' : editId ? '修改反馈资料' : '提交异常反馈'
)
const supplementReason = computed(() =>
  original.value?.events?.findLast(event => event.action === 'REQUEST_SUPPLEMENT')?.note
)
const files = ref([])
const submitError = ref('')
const pending = ref(false)
const draftLoaded = ref(false)

function restoreDraft() {
  if (editId) return
  try {
    const raw = sessionStorage.getItem(draftKey)
    if (!raw) return
    const saved = JSON.parse(raw)
    if (saved.form) {
      for (const key of Object.keys(form)) {
        if (saved.form[key] !== undefined) form[key] = saved.form[key]
      }
    }
    if (Array.isArray(saved.problems) && saved.problems.length) {
      problems.value = saved.problems.slice(0, 15).map(problem)
    }
  } catch { /* ignore corrupted draft */ }
}

function saveDraft() {
  if (!draftLoaded.value || editId) return
  try {
    sessionStorage.setItem(draftKey, JSON.stringify({
      form: { ...form },
      problems: problems.value.map(({ categories, description, otherCategory }) => ({
        categories, description, otherCategory
      }))
    }))
  } catch { /* ignore storage quota errors */ }
}

watch([() => ({ ...form }), problems], saveDraft, { deep: true })

const { data, loading, error, load } = useLoad({}, async () => {
  const [options, ticket] = await Promise.all([
    request('/quality/options'),
    editId ? request('/quality/tickets/' + editId) : null
  ])
  if (ticket) {
    if (!ticket.actions.includes('EDIT_FEEDBACK')) throw new Error('当前账号或处理阶段无法修改此反馈。')
    original.value = ticket
    for (const key of Object.keys(form)) form[key] = ticket[key] ?? (key.endsWith('Id') ? null : '')
    problems.value = ticket.problems?.length
      ? ticket.problems.map(problem)
      : [problem({ categories: [ticket.categoryCode], description: ticket.description })]
    if (ticket.severityCode && !options.severities.some(item => item.code === ticket.severityCode)) {
      options.severities.push({ code: ticket.severityCode, label: ticket.severityLabel })
    }
    if (ticket.workshopCode && !options.workshops.some(item => item.code === ticket.workshopCode)) {
      options.workshops.push({ code: ticket.workshopCode, label: ticket.workshopLabel })
    }
    for (const row of ticket.problems?.length ? ticket.problems : [{ categories: [ticket.categoryCode], categoryLabels: [ticket.categoryLabel] }]) {
      row.categories.forEach((code, index) => {
        if (!options.categories.some(item => item.code === code)) {
          options.categories.push({ code, label: row.categoryLabels[index] })
        }
      })
    }
  } else {
    restoreDraft()
  }
  draftLoaded.value = true
  return options
})

onMounted(() => { if (kinds.value.length || editId) load() })

async function submit() {
  submitError.value = ''
  const missing = problems.value.findIndex(row => !row.categories.length)
  if (missing >= 0) {
    submitError.value = '请选择问题 ' + (missing + 1) + ' 的异常分类。'
    document.getElementById('problem-' + problems.value[missing].key)?.focus()
    return
  }
  if (totalProblemChars.value > 3000) {
    submitError.value = `问题描述总字数不能超过 3000 字（当前 ${totalProblemChars.value} 字）。`
    return
  }
  pending.value = true
  try {
    const payload = {
      ...form,
      occurredOn: form.occurredOn || null,
      occurredTime: !complaint.value ? (form.occurredTime || null) : null,
      channelOther: complaint.value && form.feedbackChannel === '其他' ? form.channelOther : '',
      sourceOther: !complaint.value && form.exceptionSource === '其他' ? form.sourceOther : '',
      inspectionQuantity: form.inspectionQuantity === '' ? null : form.inspectionQuantity,
      defectiveQuantity: form.defectiveQuantity === '' ? null : form.defectiveQuantity,
      problems: problems.value.map(({ categories, description, otherCategory }) => ({
        categories, description, otherCategory
      }))
    }
    if (editId) {
      for (const file of [...files.value]) {
        await upload('/quality/tickets/' + editId + '/files', file)
        files.value = files.value.filter(item => item !== file)
      }
    }
    const ticket = editId
      ? await put('/quality/tickets/' + editId + '/feedback', payload)
      : await post('/quality/tickets', payload)
    const failed = []
    for (const file of files.value) {
      try { await upload('/quality/tickets/' + ticket.id + '/files', file) }
      catch { failed.push(file.name) }
    }
    try { sessionStorage.removeItem(draftKey) } catch { /* ignore */ }
    await router.push({
      path: '/app/quality/' + ticket.id,
      query: {
        ...(editId ? { updated: 'true' } : { created: 'true' }),
        ...(failed.length ? { attachmentError: failed.join('、') } : {})
      }
    })
  } catch (failure) {
    submitError.value = errorMessage(failure)
  } finally {
    pending.value = false
  }
}
</script>

<template>
  <PageHeader :title="title">
    <template #before><RouterLink :to="back" style="font-size: 12px">{{ editId ? '← 返回异常详情' : '← 返回异常反馈' }}</RouterLink></template>
  </PageHeader>
  <UiPanel v-if="!kinds.length && !editId"><LoadState empty title="当前账号没有异常上报权限" /></UiPanel>
  <UiPanel v-else title="异常反馈单">
    <LoadState :loading="loading" :error="error" @retry="load">
      <form class="form-stack" @submit.prevent="submit">
        <p v-if="original?.status === 'SUPPLEMENT'" class="notice warn" style="white-space: pre-wrap">{{ supplementReason }}</p>

        <h3 class="subhead">基本资料</h3>
        <div class="form-grid">
          <label v-if="original" class="ui-field"><span class="ui-field-label">反馈类型</span><input :value="kindLabels[form.kind]" readonly /></label>
          <label v-else class="ui-field">
            <span class="ui-field-label">反馈类型</span>
            <select v-model="form.kind" required>
              <option v-for="kind in kinds" :key="kind" :value="kind">{{ kindLabels[kind] }}</option>
            </select>
          </label>

          <label v-if="original" class="ui-field"><span class="ui-field-label">品质接收人</span><input :value="original.assigneeName" readonly /></label>
          <label v-else class="ui-field">
            <span class="ui-field-label">品质接收人</span>
            <select v-model="form.assigneeId" required>
              <option :value="null" disabled>选择接收人</option>
              <option v-for="item in data.assignees" :key="item.id" :value="item.id">{{ item.displayName }}</option>
            </select>
          </label>
          <p v-if="!original && !data.assignees?.length" class="notice warn form-span-full">暂无可选品质接收人，请联系管理员配置。</p>

          <label class="ui-field form-span-full">
            <span class="ui-field-label">异常标题</span>
            <input v-model.trim="form.title" maxlength="150" placeholder="例如：泵头装配后发现尺寸异常" required />
          </label>

          <label class="ui-field">
            <span class="ui-field-label">严重度</span>
            <select v-model="form.severityCode" required>
              <option disabled value="">选择等级</option>
              <option v-for="item in data.severities" :key="item.code" :value="item.code">{{ item.label }}</option>
            </select>
          </label>

          <template v-if="complaint">
            <label class="ui-field">
              <span class="ui-field-label">客户反馈日期</span>
              <input v-model="form.occurredOn" type="date" required />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">客户代码</span>
              <input v-model.trim="form.customer" maxlength="120" required />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">客户反馈人</span>
              <input v-model.trim="form.customerContact" maxlength="120" />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">反馈渠道</span>
              <select v-model="form.feedbackChannel" required>
                <option value="" disabled>选择反馈渠道</option>
                <option v-for="ch in feedbackChannels" :key="ch" :value="ch">{{ ch }}</option>
              </select>
            </label>
            <label v-if="form.feedbackChannel === '其他'" class="ui-field">
              <span class="ui-field-label">其他反馈渠道说明</span>
              <input v-model.trim="form.channelOther" maxlength="80" required />
            </label>
          </template>

          <template v-else>
            <label class="ui-field">
              <span class="ui-field-label">异常发生日期</span>
              <input v-model="form.occurredOn" type="date" required />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">异常发生时间</span>
              <input v-model="form.occurredTime" type="time" />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">发现地点</span>
              <select v-model="form.discoveryLocation" required>
                <option value="" disabled>选择发现地点</option>
                <option v-for="loc in discoveryLocations" :key="loc" :value="loc">{{ loc }}</option>
              </select>
            </label>
            <label class="ui-field">
              <span class="ui-field-label">异常来源</span>
              <select v-model="form.exceptionSource" required>
                <option value="" disabled>选择异常来源</option>
                <option v-for="src in exceptionSources" :key="src" :value="src">{{ src }}</option>
              </select>
            </label>
            <label v-if="form.exceptionSource === '其他'" class="ui-field">
              <span class="ui-field-label">其他来源说明</span>
              <input v-model.trim="form.sourceOther" maxlength="80" required />
            </label>
          </template>
        </div>

        <h3 class="subhead" style="margin-top: 4px">产品与数量</h3>
        <div class="form-grid">
          <label class="ui-field">
            <span class="ui-field-label">产品类型</span>
            <select v-model="form.productType" required>
              <option value="" disabled>选择产品类型</option>
              <option v-for="pt in productTypes" :key="pt.code" :value="pt.code">{{ pt.label }}</option>
            </select>
          </label>
          <label class="ui-field">
            <span class="ui-field-label">规格型号</span>
            <input v-model.trim="form.specification" maxlength="200" required />
          </label>
          <ResourcePicker v-model:code="form.orderCode" v-model:reference="form.orderRefId" type="ORDER" />
          <ResourcePicker v-model:code="form.productCode" v-model:reference="form.productRefId" type="PRODUCT" />
          <ResourcePicker v-model:code="form.workOrderCode" v-model:reference="form.workOrderRefId" type="WORK_ORDER" />
          <ResourcePicker v-model:code="form.batchCode" v-model:reference="form.batchRefId" type="BATCH" />
          <label class="ui-field">
            <span class="ui-field-label">{{ complaint ? '订单数量' : '检验数量' }}</span>
            <input v-model.number="form.inspectionQuantity" type="number" min="1" max="2147483647" :required="form.defectiveQuantity !== ''" />
          </label>
          <label class="ui-field">
            <span class="ui-field-label">{{ complaint ? '异常数量' : '不良数量' }}</span>
            <input v-model.number="form.defectiveQuantity" type="number" min="0" :max="form.inspectionQuantity || 2147483647" :required="form.inspectionQuantity !== ''" />
          </label>
          <p v-if="defectRate" class="muted num" style="align-self: end; padding-bottom: 6px" aria-live="polite">
            本单{{ complaint ? '异常' : '不良' }}率 {{ defectRate }}
          </p>
        </div>

        <div class="form-stack" style="margin-top: 4px">
          <div class="kv-row" style="padding: 0; border: 0">
            <h3 class="subhead" style="margin: 0">问题记录（{{ problems.length }}/15，总字数 {{ totalProblemChars }}/3000）</h3>
            <UiButton size="sm" icon="plus" :disabled="problems.length >= 15" @click="problems.push(problem())">添加问题</UiButton>
          </div>
          <fieldset v-for="(row, index) in problems" :key="row.key" :id="'problem-' + row.key" tabindex="-1" class="problem-fields form-stack">
            <legend>问题 {{ index + 1 }}</legend>
            <div class="form-stack">
              <span class="ui-field-label">异常分类（可多选）</span>
              <div class="action-row">
                <label v-for="item in data.categories" :key="item.code" class="check-label">
                  <input v-model="row.categories" :value="item.code" type="checkbox" @change="!row.categories.includes('OTHER') && (row.otherCategory = '')" />{{ item.label }}
                </label>
              </div>
            </div>
            <label v-if="row.categories.includes('OTHER')" class="ui-field">
              <span class="ui-field-label">其他分类说明</span>
              <input v-model.trim="row.otherCategory" maxlength="100" required />
            </label>
            <label class="ui-field">
              <span class="ui-field-label">问题描述</span>
              <textarea v-model.trim="row.description" maxlength="3000" placeholder="记录发生情况、影响范围或现场已采取的措施" required></textarea>
            </label>
            <div v-if="problems.length > 1">
              <UiButton variant="ghost" size="sm" @click="problems.splice(index, 1)">删除问题 {{ index + 1 }}</UiButton>
            </div>
          </fieldset>
        </div>

        <label class="ui-field"><span class="ui-field-label">整单附件</span><input type="file" multiple @change="files = Array.from($event.target.files)" /></label>
        <p v-if="submitError" role="alert" class="notice danger">{{ submitError }}</p>
        <div class="action-row" style="justify-content: flex-end">
          <UiButton :to="back">取消</UiButton>
          <UiButton variant="primary" type="submit" icon="send" :loading="pending" :disabled="!original && !data.assignees?.length">
            {{ pending ? '正在提交…' : original?.status === 'SUPPLEMENT' ? '重新提交补充资料' : editId ? '保存修改' : '提交异常' }}
          </UiButton>
        </div>
      </form>
    </LoadState>
  </UiPanel>
</template>

<style scoped>
.subhead { font-size: 13px; font-weight: 600; color: var(--ink-700); }
.problem-fields { min-width: 0; padding: 12px 14px; border: 1px solid var(--line); border-radius: var(--radius); margin: 0; }
.problem-fields legend { padding-inline: 6px; font-weight: 600; font-size: 12px; color: var(--ink-700); }
</style>
