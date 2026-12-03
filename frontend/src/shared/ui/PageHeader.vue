<script setup>
defineProps({ title: { type: String, required: true }, description: String })
</script>

<template>
  <header class="page-head">
    <div class="page-head-text"><slot name="before" /><h1>{{ title }}</h1><p v-if="description">{{ description }}</p></div>
    <div v-if="$slots.default" class="action-row"><slot /></div>
  </header>
</template>
