<script setup>
// tone colors the value: default | green | amber | red | blue
defineProps({ label: String, value: [String, Number], unit: String, hint: String, to: [String, Object], linkText: { type: String, default: '查看' }, tone: String })
</script>

<template>
  <div class="stat">
    <span class="stat-label">{{ label }}</span>
    <span class="stat-value num" :class="tone && 'tone-text-' + tone">{{ value ?? '—' }}<small v-if="unit && value != null">{{ unit }}</small></span>
    <span v-if="hint || to" class="stat-hint">{{ hint }}<RouterLink v-if="to" :to="to" :aria-label="label + linkText">{{ linkText }}</RouterLink></span>
  </div>
</template>
