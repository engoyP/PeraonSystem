<script setup>
// Horizontal filter row; renders a <form>. Default slot = fields, #actions = trailing buttons.
// showSubmit renders a "筛选" button; showReset emits reset.
defineProps({ showSubmit: Boolean, submitText: { type: String, default: '筛选' }, showReset: Boolean, resetText: { type: String, default: '重置' } })
const emit = defineEmits(['submit', 'reset'])
</script>

<template>
  <form class="filter-bar" @submit.prevent="emit('submit')">
    <slot />
    <div v-if="showSubmit || showReset || $slots.actions" class="filter-actions">
      <button v-if="showSubmit" class="button button-secondary" type="submit">{{ submitText }}</button>
      <button v-if="showReset" class="button button-ghost" type="button" @click="emit('reset')">{{ resetText }}</button>
      <slot name="actions" />
    </div>
  </form>
</template>
