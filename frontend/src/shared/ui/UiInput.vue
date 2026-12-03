<script setup>
import UiIcon from '../UiIcon.vue'

defineOptions({ inheritAttrs: false })
defineProps({
  modelValue: [String, Number],
  label: String,
  icon: String, // e.g. 'search'
  type: { type: String, default: 'text' }, // any input type, or 'textarea'
  hint: String,
  error: String
})
const emit = defineEmits(['update:modelValue'])
</script>

<template>
  <label class="ui-field" :class="$attrs.class">
    <span v-if="label" class="ui-field-label">{{ label }}</span>
    <textarea v-if="type === 'textarea'" v-bind="{ ...$attrs, class: undefined }" :value="modelValue" @input="emit('update:modelValue', $event.target.value)"></textarea>
    <span v-else class="ui-input" :class="{ 'has-icon': icon }">
      <UiIcon v-if="icon" :name="icon" :size="14" />
      <input v-bind="{ ...$attrs, class: undefined }" :type="type" :value="modelValue" @input="emit('update:modelValue', $event.target.value)" />
    </span>
    <span v-if="error" class="ui-field-error">{{ error }}</span>
    <span v-else-if="hint" class="ui-field-hint">{{ hint }}</span>
  </label>
</template>
