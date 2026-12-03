<script setup>
import { useRoute } from 'vue-router'
import PageHeader from './PageHeader.vue'
import EmptyState from './EmptyState.vue'
const route = useRoute()
</script>

<template>
  <PageHeader :title="route.meta.title" :description="route.meta.description" />
  <section class="panel"><EmptyState icon="clock" title="模块建设中" :description="'「' + route.meta.title + '」功能将在后续版本上线。'" /></section>
</template>
