<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { formatDate, post, request, session } from './api'
import UiIcon from './UiIcon.vue'
import { UiButton, UiDrawer, UiTag } from './ui'

const router = useRouter()
const open = ref(false)
const loading = ref(false)
const unreadOnly = ref(false)
const unreadCount = ref(0)
const items = ref([])
let timer = null

const categoryLabels = {
  QUALITY: { label: '异常流转', tone: 'blue' },
  REMINDER: { label: '催办/逾期', tone: 'warning' },
  EXPORT: { label: '导出任务', tone: 'success' },
  SYSTEM: { label: '系统通知', tone: 'neutral' }
}

const filtered = computed(() =>
  unreadOnly.value ? items.value.filter(i => !i.read_at) : items.value
)

async function load(silent = true) {
  if (!session.actor) return
  if (!silent) loading.value = true
  try {
    const res = await request('/notifications', { query: { limit: 40 } })
    unreadCount.value = Number(res?.unreadCount || 0)
    items.value = Array.isArray(res?.items) ? res.items : []
  } catch { /* ignore background polling errors */ }
  finally {
    if (!silent) loading.value = false
  }
}

function toggleOpen() {
  open.value = !open.value
  if (open.value) load(false)
}

async function readAll() {
  try {
    await post('/notifications/read-all')
    const now = new Date().toISOString()
    items.value.forEach(i => { if (!i.read_at) i.read_at = now })
    unreadCount.value = 0
  } catch { /* ignore */ }
}

async function openItem(item) {
  if (!item.read_at) {
    try {
      await post(`/notifications/${item.id}/read`)
      item.read_at = new Date().toISOString()
      unreadCount.value = Math.max(0, unreadCount.value - 1)
    } catch { /* ignore */ }
  }
  open.value = false
  if (item.link) {
    if (location.pathname.startsWith('/admin') && item.link.startsWith('/app')) {
      location.href = item.link
    } else {
      router.push(item.link)
    }
  }
}

watch(() => session.actor?.id, (uid) => {
  if (uid) load(true)
  else {
    items.value = []
    unreadCount.value = 0
  }
}, { immediate: true })

onMounted(() => {
  timer = setInterval(() => load(true), 30000)
})
onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <button type="button" class="icon-button bell-btn" title="站内消息通知" aria-label="站内消息通知" @click="toggleOpen">
    <UiIcon name="bell" :size="16" />
    <span v-if="unreadCount > 0" class="bell-badge num">{{ unreadCount > 99 ? '99+' : unreadCount }}</span>
  </button>

  <UiDrawer v-if="open" title="消息通知中心" @close="open = false">
    <div class="notif-toolbar">
      <label class="check-label"><input v-model="unreadOnly" type="checkbox" />仅看未读（{{ unreadCount }}）</label>
      <div class="action-row">
        <UiButton size="sm" variant="ghost" :disabled="loading" @click="load(false)">刷新</UiButton>
        <UiButton size="sm" variant="ghost" :disabled="unreadCount === 0" @click="readAll">全部已读</UiButton>
      </div>
    </div>

    <div v-if="loading && !items.length" class="muted" style="padding: 20px; text-align: center; font-size: 13px;">加载中…</div>
    <div v-else-if="!filtered.length" class="muted" style="padding: 28px 12px; text-align: center; font-size: 13px;">
      {{ unreadOnly ? '没有未读消息' : '暂无消息通知' }}
    </div>
    <ul v-else class="notif-list">
      <li v-for="item in filtered" :key="item.id" class="notif-item" :class="{ unread: !item.read_at }" @click="openItem(item)">
        <div class="notif-head">
          <UiTag :tone="(categoryLabels[item.category] || categoryLabels.SYSTEM).tone">
            {{ (categoryLabels[item.category] || categoryLabels.SYSTEM).label }}
          </UiTag>
          <span class="muted num" style="font-size: 11px;">{{ formatDate(item.created_at, true) }}</span>
        </div>
        <div class="notif-title">
          <span v-if="!item.read_at" class="unread-dot"></span>
          <strong>{{ item.title }}</strong>
        </div>
        <p v-if="item.content" class="notif-content">{{ item.content }}</p>
      </li>
    </ul>
  </UiDrawer>
</template>

<style scoped>
.bell-btn { position: relative; }
.bell-badge {
  position: absolute;
  top: 2px;
  right: 2px;
  min-width: 15px;
  height: 15px;
  padding: 0 4px;
  border-radius: 999px;
  background: #D92D20;
  color: #fff;
  font-size: 10px;
  font-weight: 600;
  line-height: 15px;
  text-align: center;
}
.notif-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 10px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--line);
  font-size: 12px;
}
.notif-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 8px; }
.notif-item {
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm, 6px);
  background: var(--surface, #fff);
  cursor: pointer;
}
.notif-item:hover { border-color: var(--brand, #1F4FD8); background: var(--surface-hover, #F9FAFB); }
.notif-item.unread { background: #F5F8FF; border-color: #C7D7FE; }
.notif-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; }
.notif-title { display: flex; align-items: center; gap: 6px; font-size: 13px; color: var(--ink-900); margin-bottom: 4px; }
.unread-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--brand, #1F4FD8); flex-shrink: 0; }
.notif-content { margin: 0; font-size: 12px; color: var(--ink-600, #475467); line-height: 1.5; }
</style>
