<script setup>
// Bordered section with optional header. flush removes body padding (for tables).
defineProps({ title: String, description: String, flush: Boolean })
</script>

<template>
  <section class="panel">
    <header v-if="title || $slots.header || $slots.actions" class="panel-header">
      <div><h2 v-if="title">{{ title }}</h2><p v-if="description" class="muted">{{ description }}</p><slot name="header" /></div>
      <div v-if="$slots.actions" class="action-row"><slot name="actions" /></div>
    </header>
    <div v-if="flush"><slot /></div>
    <div v-else class="panel-body"><slot /></div>
  </section>
</template>
