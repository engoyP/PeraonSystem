<script setup>
// tabs: [{ value, label, count }]
defineProps({ modelValue: [String, Number], tabs: { type: Array, required: true } })
const emit = defineEmits(['update:modelValue'])
</script>

<template>
  <div class="tabs" role="tablist">
    <button v-for="tab in tabs" :key="tab.value" type="button" role="tab" class="tab" :class="{ active: tab.value === modelValue }"
      :aria-selected="tab.value === modelValue" @click="emit('update:modelValue', tab.value)">
      {{ tab.label }}<span v-if="tab.count != null" class="tab-count num">{{ tab.count }}</span>
    </button>
  </div>
</template>
