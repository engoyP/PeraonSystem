<script setup>
import { computed } from 'vue'
import UiIcon from '../UiIcon.vue'

const props = defineProps({
  variant: { type: String, default: 'secondary' }, // primary | secondary | ghost | danger | link
  size: { type: String, default: 'md' }, // md | sm
  icon: String,
  iconRight: String,
  loading: Boolean,
  disabled: Boolean,
  block: Boolean,
  to: [String, Object],
  href: String,
  type: { type: String, default: 'button' }
})
const tag = computed(() => props.to ? 'RouterLink' : props.href ? 'a' : 'button')
const classes = computed(() => ['button', 'button-' + props.variant, { 'button-small': props.size === 'sm', 'button-block': props.block }])
</script>

<template>
  <RouterLink v-if="tag === 'RouterLink'" :to="to" :class="classes"><UiIcon v-if="icon" :name="icon" :size="size === 'sm' ? 14 : 16" /><slot /><UiIcon v-if="iconRight" :name="iconRight" :size="14" /></RouterLink>
  <a v-else-if="tag === 'a'" :href="href" :class="classes"><UiIcon v-if="icon" :name="icon" :size="size === 'sm' ? 14 : 16" /><slot /><UiIcon v-if="iconRight" :name="iconRight" :size="14" /></a>
  <button v-else :type="type" :class="classes" :disabled="disabled || loading">
    <UiIcon v-if="loading" name="loader" class="spin" :size="size === 'sm' ? 14 : 16" />
    <UiIcon v-else-if="icon" :name="icon" :size="size === 'sm' ? 14 : 16" />
    <slot /><UiIcon v-if="iconRight" :name="iconRight" :size="14" />
  </button>
</template>
