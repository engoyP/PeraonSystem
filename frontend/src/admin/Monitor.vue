<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { request } from '../shared/api'
import { PageHeader, UiButton, UiChart, UiPanel, UiStat, UiTag } from '../shared/ui'

const loading = ref(false)
const autoRefresh = ref(true)
const error = ref('')
const data = ref(null)
let timer = null

async function load() {
  loading.value = true
  error.value = ''
  try {
    data.value = await request('/system/metrics')
  } catch (e) {
    error.value = e.message || '加载监控数据失败'
  } finally {
    loading.value = false
  }
}

function toggleAuto() {
  autoRefresh.value = !autoRefresh.value
  if (autoRefresh.value) startTimer()
  else stopTimer()
}

function startTimer() {
  stopTimer()
  timer = setInterval(() => {
    if (!loading.value) load()
  }, 15000)
}

function stopTimer() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function formatUptime(sec) {
  if (!sec && sec !== 0) return '-'
  const d = Math.floor(sec / 86400)
  const h = Math.floor((sec % 86400) / 3600)
  const m = Math.floor((sec % 3600) / 60)
  if (d > 0) return `${d}天 ${h}小时 ${m}分`
  if (h > 0) return `${h}小时 ${m}分`
  return `${m}分钟`
}

const aiTrendOption = computed(() => {
  const rows = data.value?.ai?.dailyTrend || []
  const days = rows.map(r => r.day)
  const calls = rows.map(r => Number(r.calls || 0))
  const errors = rows.map(r => Number(r.errors || 0))
  const latency = rows.map(r => Number(r.avg_latency_ms || 0))
  return {
    tooltip: { trigger: 'axis' },
    legend: { data: ['调用次数', '失败次数', '平均耗时(ms)'], bottom: 0 },
    grid: { top: 24, left: 48, right: 56, bottom: 36 },
    xAxis: { type: 'category', data: days.length ? days : ['暂无数据'] },
    yAxis: [
      { type: 'value', name: '次数' },
      { type: 'value', name: 'ms' }
    ],
    series: [
      { name: '调用次数', type: 'bar', data: calls.length ? calls : [0], itemStyle: { color: '#1F4FD8' } },
      { name: '失败次数', type: 'bar', data: errors.length ? errors : [0], itemStyle: { color: '#D92D20' } },
      { name: '平均耗时(ms)', type: 'line', yAxisIndex: 1, smooth: true, data: latency.length ? latency : [0], itemStyle: { color: '#027A48' } }
    ]
  }
})

const tableCountRows = computed(() => {
  const c = data.value?.database?.tableCounts || {}
  return [
    { name: '员工档案 (employee)', count: c.employees ?? 0 },
    { name: '生产计划 (production_plan)', count: c.plans ?? 0 },
    { name: '品质异常单 (quality_ticket)', count: c.tickets ?? 0 },
    { name: '知识库切片 (ai_kb_chunk)', count: c.kbChunks ?? 0 },
    { name: 'AI 调用日志 (ai_call_log)', count: c.aiCalls ?? 0 }
  ]
})

onMounted(() => {
  load()
  if (autoRefresh.value) startTimer()
})

onUnmounted(stopTimer)
</script>

<template>
  <PageHeader title="系统监控" description="实时观测 API、PostgreSQL、Redis、RabbitMQ 与 AI 网关运行状态">
    <template #actions>
      <UiButton variant="ghost" @click="toggleAuto">
        {{ autoRefresh ? '自动刷新：开 (15s)' : '自动刷新：关' }}
      </UiButton>
      <UiButton :disabled="loading" @click="load">{{ loading ? '刷新中...' : '立即刷新' }}</UiButton>
    </template>
  </PageHeader>

  <div v-if="error" class="alert-box">{{ error }}</div>

  <template v-if="data">
    <div class="stat-grid">
      <UiStat label="JVM 堆内存" :value="`${data.jvm.heapUsedMb} / ${data.jvm.heapMaxMb} MB`" :hint="`使用率 ${data.jvm.heapUsagePct}% · 线程 ${data.jvm.threadCount}`" />
      <UiStat label="PostgreSQL" :value="data.database.connected ? `${data.database.latencyMs} ms` : '异常'" :hint="data.database.poolMax ? `连接池 ${data.database.poolActive}/${data.database.poolMax} (空闲 ${data.database.poolIdle})` : '数据库连通性'" />
      <UiStat label="Redis 缓存" :value="data.redis.connected ? `${data.redis.latencyMs} ms` : '异常'" :hint="data.redis.connected ? '会话与看板缓存正常' : (data.redis.error || '未连接')" />
      <UiStat label="RabbitMQ 队列" :value="data.rabbitmq.connected ? `${data.rabbitmq.latencyMs} ms` : '异常'" :hint="data.rabbitmq.connected ? `交换机 ${data.rabbitmq.exchange}` : (data.rabbitmq.error || '未连接')" />
      <UiStat label="AI 近 7 天调用" :value="`${data.ai.calls7d} 次`" :hint="`成功率 ${data.ai.successRate7d}% · 均耗 ${data.ai.avgLatencyMs7d} ms`" />
    </div>

    <div class="split-grid" style="margin-top: 16px;">
      <UiPanel title="中间件与服务健康状态">
        <div class="health-list">
          <div class="health-row">
            <span>Spring Boot API (Java {{ data.jvm.javaVersion }})</span>
            <div class="health-meta">
              <span class="muted">运行时长 {{ formatUptime(data.jvm.uptimeSeconds) }}</span>
              <UiTag tone="success">运行中</UiTag>
            </div>
          </div>
          <div class="health-row">
            <span>PostgreSQL 17 + pgvector</span>
            <div class="health-meta">
              <span class="muted">延迟 {{ data.database.latencyMs }} ms</span>
              <UiTag :tone="data.database.connected ? 'success' : 'danger'">{{ data.database.connected ? '正常' : '异常' }}</UiTag>
            </div>
          </div>
          <div class="health-row">
            <span>Redis 7 缓存</span>
            <div class="health-meta">
              <span class="muted">延迟 {{ data.redis.latencyMs }} ms</span>
              <UiTag :tone="data.redis.connected ? 'success' : 'danger'">{{ data.redis.connected ? '正常' : '异常' }}</UiTag>
            </div>
          </div>
          <div class="health-row">
            <span>RabbitMQ 4 消息队列</span>
            <div class="health-meta">
              <span class="muted">延迟 {{ data.rabbitmq.latencyMs }} ms</span>
              <UiTag :tone="data.rabbitmq.connected ? 'success' : 'danger'">{{ data.rabbitmq.connected ? '正常' : '异常' }}</UiTag>
            </div>
          </div>
          <div class="health-row">
            <span>AI 模型网关</span>
            <div class="health-meta">
              <span class="muted">已绑定 {{ data.ai.activeRoutes }} 条场景路由 · 7日 Token {{ data.ai.totalTokens7d }}</span>
              <UiTag :tone="data.ai.activeRoutes > 0 ? 'success' : 'warning'">{{ data.ai.activeRoutes > 0 ? '已就绪' : '待配置' }}</UiTag>
            </div>
          </div>
        </div>

        <div class="ext-links">
          <a href="http://localhost:13000" target="_blank" rel="noreferrer">打开 Grafana 仪表盘 (13000)</a>
          <a href="http://localhost:19090" target="_blank" rel="noreferrer">打开 Prometheus (19090)</a>
          <a href="http://localhost:15672" target="_blank" rel="noreferrer">打开 RabbitMQ 管理台 (15672)</a>
        </div>
      </UiPanel>

      <UiPanel title="核心数据表规模">
        <table class="simple-table">
          <thead>
            <tr>
              <th>数据表</th>
              <th style="text-align: right;">记录数</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in tableCountRows" :key="row.name">
              <td>{{ row.name }}</td>
              <td class="num">{{ row.count }}</td>
            </tr>
          </tbody>
        </table>
      </UiPanel>
    </div>

    <UiPanel title="AI 中台近 7 天调用趋势与平均耗时" style="margin-top: 16px;">
      <UiChart :option="aiTrendOption" height="280px" />
    </UiPanel>
  </template>
</template>

<style scoped>
.stat-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); gap: 12px; }
.health-list { display: flex; flex-direction: column; }
.health-row { display: flex; align-items: center; justify-content: space-between; padding: 10px 0; border-bottom: 1px solid var(--line-subtle); font-size: 13px; }
.health-row:last-child { border-bottom: none; }
.health-meta { display: flex; align-items: center; gap: 10px; }
.ext-links { display: flex; flex-wrap: wrap; gap: 16px; margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--line-subtle); font-size: 12px; }
.ext-links a { color: var(--brand); text-decoration: none; }
.ext-links a:hover { text-decoration: underline; }
.simple-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.simple-table th, .simple-table td { padding: 8px 10px; border-bottom: 1px solid var(--line-subtle); text-align: left; }
.simple-table th { color: var(--ink-500); font-weight: 500; font-size: 12px; }
.simple-table .num { text-align: right; font-variant-numeric: tabular-nums; font-weight: 500; }
.alert-box { padding: 10px 14px; border: 1px solid #FECDCA; background: #FEF3F2; color: #B42318; border-radius: 6px; margin-bottom: 14px; font-size: 13px; }
</style>
