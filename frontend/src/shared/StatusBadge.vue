<script setup>
import { computed } from 'vue'
import { statusLabels } from './api'
import UiTag from './ui/UiTag.vue'

// Status code → UiTag with a consistent tone mapping.
const props = defineProps({ value: [String, Boolean], label: String })
const tone = computed(() => {
  if (['CLOSED', 'VERIFIED', 'READY', 'PUBLISHED', true, 'ACTIVE'].includes(props.value)) return 'green'
  if (['SUPPLEMENT', 'FAILED', 'REJECTED'].includes(props.value)) return 'red'
  if (['WAITING_ACCEPTANCE', 'COMPLETED', 'SUBMITTED', 'PENDING', 'QUEUED', 'OPEN'].includes(props.value)) return 'amber'
  if (['ARCHIVED', 'WITHDRAWN', 'INACTIVE', false, 'DISABLED', 'SKIPPED'].includes(props.value)) return 'neutral'
  return 'blue'
})
const text = computed(() => props.label || statusLabels[props.value] ||
  (typeof props.value === 'boolean' ? (props.value ? '启用' : '停用') : props.value) || '—')
</script>

<template><UiTag :tone="tone" dot>{{ text }}</UiTag></template>
