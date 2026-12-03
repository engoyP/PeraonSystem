<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { errorMessage, request, resourceLabels } from '../shared/api'

const props = defineProps({ type: { type: String, required: true } })
const code = defineModel('code', { type: String, default: '' })
const reference = defineModel('reference', { type: Number, default: null })
const choices = ref([])
const busy = ref(false)
const error = ref('')
const open = ref(false)
const selected = ref(null)
const field = ref()
const label = computed(() => resourceLabels[props.type] + '编号')
let timer
let controller

function close() {
  clearTimeout(timer)
  controller?.abort()
  open.value = false
}

async function search() {
  clearTimeout(timer)
  controller?.abort()
  const pending = new AbortController()
  controller = pending
  busy.value = true
  error.value = ''
  open.value = true
  try {
    choices.value = await request('/masterdata', { query: { type: props.type, search: code.value }, signal: pending.signal })
  } catch (failure) {
    if (failure.name !== 'AbortError') error.value = errorMessage(failure)
  } finally { if (controller === pending) busy.value = false }
}

function change() {
  selected.value = null
  reference.value = null
  clearTimeout(timer)
  timer = setTimeout(search, 220)
}

function pick(choice) {
  selected.value = choice
  code.value = choice.code
  reference.value = choice.id
  close()
  field.value?.focus()
}

watch(reference, value => { if (!value) selected.value = null })
onBeforeUnmount(close)
</script>

<template>
  <div class="reference-picker" @keydown.esc.stop="close" @focusout="event => { if (!event.currentTarget.contains(event.relatedTarget)) close() }">
    <label class="ui-field">
      <span class="ui-field-label">{{ label }}</span>
      <input ref="field" v-model.trim="code" maxlength="100" autocomplete="off" placeholder="查找已有编号或直接填写"
        @input="change" @keydown.down.prevent="search" />
    </label>
    <p v-if="selected" class="ui-field-hint" style="margin-top: 3px">已关联 {{ selected.name || selected.code }}</p>
    <div v-if="open" class="reference-results" aria-live="polite">
      <p v-if="busy">正在查找…</p>
      <p v-else-if="error">{{ error }}</p>
      <p v-else-if="!choices.length">未匹配，保留填写的编号。</p>
      <ul v-else>
        <li v-for="choice in choices.slice(0, 12)" :key="choice.id">
          <button type="button" @click="pick(choice)"><strong>{{ choice.code }}</strong><span>{{ choice.name }}<template v-if="choice.source"> · {{ choice.source }}</template></span></button>
        </li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.reference-picker { position: relative; min-width: 0; }
.reference-results { position: absolute; z-index: 10; top: 100%; left: 0; right: 0; margin-top: 2px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--surface); box-shadow: var(--shadow-overlay); overflow: auto; max-height: 220px; }
.reference-results p { padding: 8px 10px; color: var(--ink-500); font-size: 12px; }
.reference-results ul { list-style: none; padding: 4px; margin: 0; }
.reference-results button { display: flex; gap: 8px; align-items: baseline; width: 100%; text-align: left; background: transparent; border: 0; border-radius: var(--radius-sm); padding: 6px 8px; color: var(--ink-900); cursor: pointer; font-size: 12px; }
.reference-results button:hover { background: var(--brand-soft); }
.reference-results button span { color: var(--ink-500); overflow-wrap: anywhere; }
</style>
