import { createApp, h } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import Portal from '../shared/Portal.vue'
import '../shared/style.css'
import { PlaceholderPage } from '../shared/ui'
import AdminOverview from './AdminOverview.vue'
import Employees from './Employees.vue'
import Roster from './Roster.vue'
import Skills from './Skills.vue'
import Records from './Records.vue'
import Models from './Models.vue'
import KnowledgeBase from './KnowledgeBase.vue'
import Imports from './Imports.vue'
import DocumentAdmin from './DocumentAdmin.vue'
import Knowledge from './Knowledge.vue'
import Audit from './Audit.vue'
import Monitor from './Monitor.vue'

const sections = [
  { label: '管理工作台', items: [
    { path: '/admin', label: '管理概览', icon: 'dashboard', component: AdminOverview }
  ] },
  { label: '人员与班组', items: [
    { path: '/admin/employees', label: '人员管理', icon: 'staff', component: Employees, description: '员工档案、入离调转与账号关联' },
    { path: '/admin/roster', label: '班组排班', icon: 'schedule', component: Roster, description: '班组配置与周/月排班日历' },
    { path: '/admin/skills', label: '技能矩阵', icon: 'skill', component: Skills, description: '人员技能等级与上岗资格证书' }
  ] },
  { label: '组织与规则', items: [
    { path: '/admin/users', label: '用户与账号', icon: 'users', permission: 'admin.identity', component: Records, props: { type: 'users' } },
    { path: '/admin/departments', label: '组织与部门', icon: 'building', permission: 'admin.identity', component: Records, props: { type: 'departments' } },
    { path: '/admin/roles', label: '角色与数据权限', icon: 'shield', permission: 'admin.identity', component: Records, props: { type: 'roles' } },
    { path: '/admin/dictionary', label: '业务字典', icon: 'settings', permission: 'admin.dictionary', component: Records, props: { type: 'dictionary' } }
  ] },
  { label: 'AI 中台', items: [
    { path: '/admin/models', label: '模型管理', icon: 'model', component: Models, description: '模型供应商配置、场景路由与用量统计' },
    { path: '/admin/kb', label: '知识库', icon: 'library', component: KnowledgeBase, description: '知识库集合、文档分段与检索测试' }
  ] },
  { label: '数据与运维', items: [
    { path: '/admin/imports', label: '生产数据导入', icon: 'database', permission: 'admin.import', component: Imports },
    { path: '/admin/documents', label: '受控资料发布', icon: 'folder', permission: 'admin.documents', component: DocumentAdmin },
    { path: '/admin/knowledge', label: '知识库索引', icon: 'sparkles', permission: 'admin.knowledge', component: Knowledge },
    { path: '/admin/monitor', label: '系统监控', icon: 'dashboard', component: Monitor, description: 'API、PostgreSQL、Redis、RabbitMQ 与 AI 实时指标' },
    { path: '/admin/audit', label: '操作日志', icon: 'history', permission: 'admin.audit', component: Audit }
  ] }
]
const routes = sections.flatMap(section => section.items.map(item => ({
  path: item.path, component: item.component,
  props: item.path === '/admin' ? { sections } : item.props,
  meta: { title: item.label, description: item.description, permission: item.permission }
})))
routes.push({ path: '/admin/:pathMatch(.*)*', redirect: '/admin' })
const router = createRouter({ history: createWebHistory(), routes, scrollBehavior: () => ({ top: 0 }) })
createApp({ render: () => h(Portal, { admin: true, sections }) }).use(router).mount('#app')
