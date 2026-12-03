<script setup>
// tone: neutral | blue | green | amber | red
defineProps({ tone: { type: String, default: 'neutral' }, dot: Boolean })
</script>

<template><span class="tag" :class="'tag-' + tone"><i v-if="dot" class="tag-dot"></i><slot /></span></template>
