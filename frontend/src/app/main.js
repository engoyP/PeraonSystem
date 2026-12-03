import { createApp, h } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import Portal from '../shared/Portal.vue'
import '../shared/style.css'
import { PlaceholderPage } from '../shared/ui'
import Workbench from './Workbench.vue'
import Plans from './Plans.vue'
import Schedule from './Schedule.vue'
import WorkReport from './WorkReport.vue'
import Progress from './Progress.vue'
import Tickets from './Tickets.vue'
import TicketDetail from './TicketDetail.vue'
import NewTicket from './NewTicket.vue'
import Documents from './Documents.vue'
import Analytics from './Analytics.vue'
import Assistant from './Assistant.vue'
import WeeklyReport from './WeeklyReport.vue'
import TimingMonitor from './TimingMonitor.vue'

const sections = [
  { label: '现场作业', items: [
    { path: '/app', label: '工作台', icon: 'dashboard', component: Workbench },
    { path: '/app/plans', label: '生产计划', icon: 'plan', component: Plans, description: '生产计划创建、下达与状态跟踪' },
    { path: '/app/schedule', label: '排产', icon: 'schedule', component: Schedule, description: '按产线与日期安排工序任务' },
    { path: '/app/report', label: '报工', icon: 'report', component: WorkReport, description: '工序开工、完工、良品与报废登记' },
    { path: '/app/progress', label: '进度', icon: 'progress', component: Progress, description: '计划达成率、在制品与交期风险' }
  ] },
  { label: '品质与资料', items: [
    { path: '/app/quality', label: '异常反馈', icon: 'clipboard', permission: 'quality.read', component: Tickets },
    { path: '/app/timing-monitor', label: '时效监控', icon: 'schedule', permission: 'quality.read', component: TimingMonitor },
    { path: '/app/documents', label: '资料中心', icon: 'folder', permission: 'docs.read', component: Documents }
  ] },
  { label: '数据与助手', items: [
    { path: '/app/analytics', label: '品质看板', icon: 'chart', permission: 'analytics.read', component: Analytics },
    { path: '/app/assistant', label: 'AI 助手', icon: 'sparkles', anyPermission: ['docs.read', 'analytics.read', 'quality.read'], component: Assistant },
    { path: '/app/reports', label: 'AI 周报', icon: 'report', anyPermission: ['analytics.read', 'quality.read', 'production.read'], component: WeeklyReport }
  ] }
]
const routes = sections.flatMap(section => section.items.map(item => ({
  path: item.path, component: item.component, meta: {
    title: item.label,
    description: item.description,
    permission: item.path === '/app' ? 'quality.read' : item.permission,
    anyPermission: item.anyPermission
  }
})))
routes.push(
  { path: '/app/quality/new', component: NewTicket, meta: { title: '提交异常反馈', section: '异常反馈', permission: 'quality.read' } },
  { path: '/app/quality/:id(\\d+)/edit', component: NewTicket, meta: { title: '修改反馈资料', section: '异常反馈', permission: 'quality.read' } },
  { path: '/app/quality/:id(\\d+)', component: TicketDetail, meta: { title: '异常详情', section: '异常反馈', permission: 'quality.read' } },
  { path: '/app/:pathMatch(.*)*', redirect: '/app' }
)
const router = createRouter({ history: createWebHistory(), routes, scrollBehavior: () => ({ top: 0 }) })
createApp({ render: () => h(Portal, { sections }) }).use(router).mount('#app')
