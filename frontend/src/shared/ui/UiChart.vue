<script setup>
import { onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { THEME, echarts } from '../charts'

// option: ECharts option object; height: CSS height
const props = defineProps({ option: { type: Object, required: true }, height: { type: [Number, String], default: 240 }, ariaLabel: String })
const emit = defineEmits(['chart-click'])
const el = ref()
const chart = shallowRef()
let observer
onMounted(() => {
  chart.value = echarts.init(el.value, THEME)
  chart.value.setOption(props.option)
  chart.value.on('click', params => emit('chart-click', params))
  observer = new ResizeObserver(() => chart.value?.resize())
  observer.observe(el.value)
})
watch(() => props.option, value => chart.value?.setOption(value, true), { deep: true })
onBeforeUnmount(() => { observer?.disconnect(); chart.value?.dispose() })
defineExpose({ chart })
</script>

<template><div ref="el" role="img" :aria-label="ariaLabel" :style="{ height: typeof height === 'number' ? height + 'px' : height, width: '100%' }"></div></template>
