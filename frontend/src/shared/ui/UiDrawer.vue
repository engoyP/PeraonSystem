<script setup>
import { nextTick, onUnmounted, ref, watch } from 'vue'
import UiIcon from '../UiIcon.vue'

// Use with v-if (mount = open) or with :open. Emits close on Esc / backdrop / close button.
const props = defineProps({
  title: { type: String, required: true },
  subtitle: String,
  open: { type: Boolean, default: true },
  width: { type: [Number, String], default: 520 },
  wide: Boolean // shortcut for 680px
})
const emit = defineEmits(['close'])
const dialog = ref()
let opener
watch(() => props.open, async value => {
  await nextTick()
  if (!dialog.value) return
  if (value && !dialog.value.open) { opener = document.activeElement; dialog.value.showModal() }
  else if (!value && dialog.value.open) { dialog.value.close(); opener?.focus?.() }
}, { immediate: true })
onUnmounted(() => opener?.focus?.())
</script>

<template>
  <dialog ref="dialog" class="drawer" :style="{ '--drawer-width': wide ? '680px' : typeof width === 'number' ? width + 'px' : width }"
    aria-labelledby="drawer-title" @cancel.prevent="emit('close')" @click.self="emit('close')">
    <div class="drawer-panel">
      <header class="drawer-header">
        <div><h2 id="drawer-title">{{ title }}</h2><p v-if="subtitle" class="drawer-subtitle">{{ subtitle }}</p></div>
        <slot name="actions" />
        <button class="icon-button" type="button" aria-label="关闭" @click="emit('close')"><UiIcon name="x" :size="16" /></button>
      </header>
      <div class="drawer-body"><slot /></div>
      <footer v-if="$slots.footer" class="drawer-footer"><slot name="footer" /></footer>
    </div>
  </dialog>
</template>
