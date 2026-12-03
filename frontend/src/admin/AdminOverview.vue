<script setup>
import { computed } from 'vue'
import { can } from '../shared/api'
import UiIcon from '../shared/UiIcon.vue'
import { EmptyState, PageHeader, UiPanel } from '../shared/ui'

const props = defineProps({ sections: Array })
const groups = computed(() => props.sections.map(section => ({
  ...section,
  items: section.items.filter(item => item.path !== '/admin' && (!item.permission || can(item.permission)))
})).filter(section => section.items.length))
</script>

<template>
  <PageHeader title="管理概览" description="人员、组织、AI 中台与运维入口" />
  <div v-if="groups.length" class="split-grid">
    <UiPanel v-for="group in groups" :key="group.label" :title="group.label" flush>
      <ul class="admin-links">
        <li v-for="item in group.items" :key="item.path">
          <RouterLink :to="item.path" class="admin-entry">
            <UiIcon :name="item.icon" :size="16" class="entry-icon" />
            <div class="entry-text">
              <strong>{{ item.label }}</strong>
              <span v-if="item.description" class="muted">{{ item.description }}</span>
            </div>
            <UiIcon name="right" :size="15" class="entry-arrow" />
          </RouterLink>
        </li>
      </ul>
    </UiPanel>
  </div>
  <UiPanel v-else><EmptyState icon="shield" title="当前账号未分配专项管理权限" description="请联系授权管理员。" /></UiPanel>
</template>

<style scoped>
.admin-links { margin: 0; padding: 0; list-style: none; }
.admin-links > li + li { border-top: 1px solid var(--line-subtle); }
.admin-entry { display: flex; align-items: center; gap: 10px; padding: 10px 16px; color: var(--ink-900); }
.admin-entry:hover { background: var(--surface-hover); text-decoration: none; color: var(--brand); }
.entry-icon { color: var(--ink-500); flex-shrink: 0; }
.admin-entry:hover .entry-icon { color: var(--brand); }
.entry-text { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.entry-text strong { font-size: 13px; font-weight: 500; }
.entry-text span { font-size: 12px; }
.entry-arrow { color: var(--ink-400); flex-shrink: 0; }
</style>
