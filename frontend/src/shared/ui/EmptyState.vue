<script setup>
import UiIcon from '../UiIcon.vue'
defineProps({ title: { type: String, default: '暂无记录' }, description: String, icon: { type: String, default: 'inbox' }, compact: Boolean })
</script>

<template>
  <div class="empty-state" :class="{ compact }">
    <UiIcon :name="icon" :size="20" class="empty-icon" />
    <strong>{{ title }}</strong>
    <p v-if="description">{{ description }}</p>
    <div v-if="$slots.default" class="action-row"><slot /></div>
  </div>
</template>
