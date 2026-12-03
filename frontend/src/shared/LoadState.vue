<script setup>
import UiIcon from './UiIcon.vue'
import EmptyState from './ui/EmptyState.vue'
defineProps({ loading: Boolean, error: String, empty: Boolean, title: String, message: String, compact: Boolean })
defineEmits(['retry'])
</script>

<template>
  <div v-if="loading" class="dt-state" :class="{ compact }" role="status" aria-live="polite"><UiIcon name="loader" class="spin" :size="16" />正在加载</div>
  <EmptyState v-else-if="error" icon="alert" title="加载失败" :description="error" :compact="compact" role="alert">
    <button class="button button-secondary button-small" type="button" @click="$emit('retry')">重试</button>
  </EmptyState>
  <EmptyState v-else-if="empty" :title="title || '暂无记录'" :description="message" :compact="compact"><slot name="empty" /></EmptyState>
  <slot v-else />
</template>
