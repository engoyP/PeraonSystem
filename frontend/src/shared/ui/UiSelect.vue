<script setup>
import { computed } from 'vue'

defineOptions({ inheritAttrs: false })
const props = defineProps({
  modelValue: [String, Number, Boolean, null],
  label: String,
  // [{ value, label, disabled }] | ['A', 'B'] | { code: label }
  options: { type: [Array, Object], default: () => [] },
  placeholder: String // renders a first option with value '' (or null when nullable)
  ,nullable: Boolean
})
const emit = defineEmits(['update:modelValue', 'change'])
const normalized = computed(() => Array.isArray(props.options)
  ? props.options.map(item => typeof item === 'object' && item !== null ? item : { value: item, label: String(item) })
  : Object.entries(props.options).map(([value, label]) => ({ value, label })))
const index = computed(() => normalized.value.findIndex(item => item.value === props.modelValue))
function change(event) {
  const i = Number(event.target.value)
  const value = i < 0 ? (props.nullable ? null : '') : normalized.value[i].value
  emit('update:modelValue', value)
  emit('change', value)
}
</script>

<template>
  <label class="ui-field" :class="$attrs.class">
    <span v-if="label" class="ui-field-label">{{ label }}</span>
    <select v-bind="{ ...$attrs, class: undefined }" :value="index" @change="change">
      <option v-if="placeholder !== undefined" :value="-1">{{ placeholder }}</option>
      <option v-for="(item, i) in normalized" :key="String(item.value)" :value="i" :disabled="item.disabled">{{ item.label }}</option>
    </select>
  </label>
</template>
