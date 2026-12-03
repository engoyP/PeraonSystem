<script setup>
// Kept for compatibility; prefer UiDrawer from shared/ui.
import UiDrawer from './ui/UiDrawer.vue'
defineProps({ title: { type: String, required: true }, wide: Boolean })
const emit = defineEmits(['close'])
</script>

<template>
  <UiDrawer :title="title" :wide="wide" @close="emit('close')"><slot /></UiDrawer>
</template>
