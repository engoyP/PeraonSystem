<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { can, errorMessage, post, request, session } from './api'
import NotificationBell from './NotificationBell.vue'
import UiIcon from './UiIcon.vue'

const props = defineProps({ admin: Boolean, sections: Array })
const route = useRoute()
const mobileOpen = ref(false)
const collapsed = ref(localStorage.getItem('sidebar:collapsed') === '1')
const loginBusy = ref(false)
const logoutBusy = ref(false)
const error = ref('')
const username = ref('')
const password = ref('')
const usernameField = ref()
const date = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'numeric', day: 'numeric', weekday: 'short'
}).format(new Date())
const title = computed(() => props.admin ? '管理控制台' : '业务工作台')
const home = computed(() => props.admin ? '/admin' : '/app')
const onHome = computed(() => route.matched.at(-1)?.path === home.value)
const activeSections = computed(() => props.sections.map(section => ({
  ...section,
  items: section.items.filter(item => (!item.permission || can(item.permission)) &&
    (!item.anyPermission || item.anyPermission.some(can)))
})).filter(section => section.items.length))
const initials = computed(() => session.actor?.displayName?.slice(0, 2) || '账号')
const authorized = computed(() => !props.admin || can('admin.enter'))
const canViewRoute = computed(() => (!route.meta.permission || can(route.meta.permission)) &&
  (!route.meta.anyPermission || route.meta.anyPermission.some(can)))
const assistantLayout = computed(() => route.path === '/app/assistant' && canViewRoute.value)

watch(() => route.fullPath, () => { mobileOpen.value = false })
watch(() => route.meta.title, value => {
  document.title = (value || title.value) + ' · Peraon 制造管理'
}, { immediate: true })

function toggleCollapse() {
  collapsed.value = !collapsed.value
  localStorage.setItem('sidebar:collapsed', collapsed.value ? '1' : '0')
}

async function loadSession() {
  error.value = ''
  try { session.actor = await request('/session') }
  catch (failure) {
    if (failure.status !== 401) error.value = errorMessage(failure)
  } finally { session.ready = true }
}

async function login() {
  loginBusy.value = true
  error.value = ''
  try {
    session.actor = await post('/session', { username: username.value.trim(), password: password.value })
    password.value = ''
  } catch (failure) {
    error.value = failure.status === 401 ? '用户名或密码错误，请重新输入。' : errorMessage(failure)
  } finally { loginBusy.value = false }
}

async function logout(focusLogin = false) {
  logoutBusy.value = true
  error.value = ''
  try {
    await request('/session', { method: 'DELETE' })
    session.actor = null
    mobileOpen.value = false
    username.value = ''
    password.value = ''
    if (focusLogin) {
      await nextTick()
      usernameField.value?.focus()
    }
  } catch (failure) { error.value = errorMessage(failure) }
  finally { logoutBusy.value = false }
}

onMounted(loadSession)
</script>

<template>
  <div v-if="!session.ready" class="login-screen" role="status"><UiIcon name="loader" class="spin" :size="24" /></div>
  <main v-else-if="!session.actor" class="login-screen">
    <section class="login-panel">
      <div class="login-brand"><span class="brand-mark"><UiIcon name="factory" :size="16" /></span><span>Peraon 制造管理</span></div>
      <h1>{{ title }}</h1>
      <form class="form-stack" @submit.prevent="login">
        <label class="ui-field"><span class="ui-field-label">用户名</span><input ref="usernameField" v-model="username" name="username" autocomplete="username" autocapitalize="none" required /></label>
        <label class="ui-field"><span class="ui-field-label">密码</span><input v-model="password" name="password" type="password" autocomplete="current-password" required /></label>
        <p v-if="error" class="notice danger" role="alert">{{ error }}</p>
        <button class="button button-primary button-block" :disabled="loginBusy" type="submit">
          <UiIcon v-if="loginBusy" name="loader" class="spin" :size="14" />{{ loginBusy ? '正在登录…' : '登录' }}
        </button>
      </form>
      <a class="login-switch" :href="admin ? '/app' : '/admin'">进入{{ admin ? '员工端' : '管理端' }}<UiIcon name="arrow" :size="14" /></a>
    </section>
  </main>
  <main v-else-if="!authorized" class="login-screen">
    <section class="login-panel">
      <div class="login-brand"><span class="brand-mark"><UiIcon name="shield" :size="16" /></span><span>权限校验</span></div>
      <h1>需要管理员授权</h1>
      <p class="muted">当前登录 <strong>{{ session.actor.displayName }}</strong>（{{ session.actor.username }}），请使用有管理权限的账号登录。</p>
      <div class="action-row">
        <button class="button button-primary" type="button" :disabled="logoutBusy" @click="logout(true)">切换账号</button>
        <a class="button button-secondary" href="/app">返回员工端</a>
      </div>
      <p v-if="error" class="notice danger" role="alert">{{ error }}</p>
    </section>
  </main>
  <div v-else class="shell" :class="{ 'assistant-shell': assistantLayout }">
    <a class="skip-link" href="#main-content">跳至内容</a>
    <button v-if="mobileOpen" class="nav-overlay" aria-label="关闭导航" type="button" @click="mobileOpen = false"></button>
    <aside class="sidebar" :class="{ collapsed, 'mobile-open': mobileOpen }">
      <RouterLink :to="home" class="brand" :title="collapsed ? 'Peraon 制造管理' : undefined">
        <span class="brand-mark"><UiIcon name="factory" :size="16" /></span>
        <span v-if="!collapsed" class="brand-text"><strong>Peraon</strong><small>{{ admin ? '管理控制台' : '制造工作台' }}</small></span>
      </RouterLink>
      <nav class="sidebar-nav" :aria-label="title">
        <div v-for="section in activeSections" :key="section.label">
          <p class="nav-section-label">{{ section.label }}</p>
          <RouterLink v-for="item in section.items" :key="item.path" :to="item.path" class="nav-link"
            :title="collapsed ? item.label : undefined"
            :class="{ active: item.path === route.path || item.path !== home && route.path.startsWith(item.path + '/') }">
            <UiIcon :name="item.icon" :size="16" /><span>{{ item.label }}</span>
          </RouterLink>
        </div>
      </nav>
      <footer class="sidebar-foot">
        <a v-if="admin || can('admin.enter')" class="nav-link switch-portal" :href="admin ? '/app' : '/admin'"
          :title="collapsed ? (admin ? '切换到员工端' : '切换到管理端') : undefined">
          <UiIcon :name="admin ? 'dashboard' : 'shield'" :size="16" />
          <span>{{ admin ? '切换到员工端' : '切换到管理端' }}</span>
          <UiIcon name="arrow" :size="14" class="nav-arrow" />
        </a>
      </footer>
    </aside>
    <div class="workspace">
      <header class="topbar">
        <div class="topbar-left">
          <button type="button" class="icon-button mobile-menu" aria-label="打开导航" :aria-expanded="mobileOpen" @click="mobileOpen = !mobileOpen"><UiIcon name="menu" :size="18" /></button>
          <button type="button" class="icon-button collapse-toggle" :title="collapsed ? '展开导航' : '收起导航'" :aria-label="collapsed ? '展开导航' : '收起导航'" @click="toggleCollapse">
            <UiIcon :name="collapsed ? 'expand' : 'collapse'" :size="16" />
          </button>
          <div class="breadcrumb">
            <span>{{ title }}</span>
            <UiIcon name="right" :size="14" />
            <strong>{{ route.meta.section || route.meta.title || title }}</strong>
          </div>
        </div>
        <div class="topbar-meta">
          <span class="today num"><UiIcon name="calendar" :size="14" />{{ date }}</span>
          <NotificationBell />
          <div class="account" role="group" aria-label="当前登录账号">
            <span class="avatar" aria-hidden="true">{{ initials }}</span>
            <div class="account-name">
              <strong>{{ session.actor.displayName }}</strong>
              <span>{{ session.actor.username }}</span>
            </div>
            <button type="button" class="icon-button" title="退出登录" aria-label="退出登录" :disabled="logoutBusy" @click="logout()"><UiIcon name="logout" :size="15" /></button>
          </div>
        </div>
      </header>
      <main id="main-content" class="main-content" tabindex="-1">
        <p v-if="error" class="notice danger" role="alert">{{ error }}</p>
        <RouterView v-if="canViewRoute" v-slot="{ Component }">
          <KeepAlive include="Assistant"><component :is="Component" /></KeepAlive>
        </RouterView>
        <template v-else>
          <header class="page-head"><h1>{{ route.meta.title || title }}</h1></header>
          <section class="panel state-panel" aria-labelledby="permission-title">
            <h2 id="permission-title">{{ !admin && onHome ? '工作台需要品质业务权限' : '此页面需要相应授权' }}</h2>
            <p class="muted">当前登录 <strong>{{ session.actor.displayName }}</strong>（{{ session.actor.username }}）。请切换到有权限的账号，或联系管理员授权。</p>
            <div class="action-row">
              <button class="button button-primary" type="button" :disabled="logoutBusy" @click="logout(true)">切换账号</button>
              <a v-if="!admin && can('admin.identity')" class="button button-secondary" href="/admin/users">查看用户与账号</a>
              <a v-else-if="!admin && can('admin.enter')" class="button button-secondary" href="/admin">进入管理控制台</a>
              <RouterLink v-else-if="!onHome" class="button button-secondary" :to="home">返回工作台</RouterLink>
            </div>
          </section>
        </template>
      </main>
    </div>
  </div>
</template>
