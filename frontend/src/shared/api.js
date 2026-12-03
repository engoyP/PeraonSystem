import { reactive } from 'vue'

export const session = reactive({ actor: null, ready: false })

export function can(permission) {
  return Boolean(session.actor?.permissions?.includes(permission))
}

export async function request(path, { method = 'GET', body, query, signal } = {}) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(query ?? {})) {
    if (value !== undefined && value !== null && value !== '') params.set(key, value)
  }
  const url = '/api' + path + (params.size ? '?' + params : '')
  const multipart = body instanceof FormData
  const response = await fetch(url, {
    method,
    credentials: 'same-origin',
    headers: multipart || body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: multipart || body === undefined ? body : JSON.stringify(body),
    signal
  })
  const isJson = response.headers.get('Content-Type')?.includes('json')
  const data = isJson ? await response.json() : null
  if (!response.ok) {
    if (response.status === 401 && path !== '/session') session.actor = null
    const error = new Error(data?.message || (response.status === 401 ? '请登录后继续' :
      response.status === 403 ? '当前账号没有执行此操作的权限' :
      response.status === 404 ? '未找到相关记录' : '操作失败，请重试'))
    error.status = response.status
    throw error
  }
  return data
}

export function upload(path, file) {
  const data = new FormData()
  data.set('file', file)
  return request(path, { method: 'POST', body: data })
}

export const post = (path, body) => request(path, { method: 'POST', body })
export const put = (path, body) => request(path, { method: 'PUT', body })

export function formatDate(value, includeTime = false) {
  if (!value) return '—'
  if (/^\d{4}-\d\d-\d\d$/.test(value)) return value
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    ...(includeTime && { hour: '2-digit', minute: '2-digit', hour12: false })
  }).format(date).replaceAll('/', '-')
}

export const statusLabels = {
  WAITING_ACCEPTANCE: '待接单', SUPPLEMENT: '待补充', CONFIRMATION: '待确认',
  RESPONSIBILITY: '待划分责任', IMPROVEMENT: '改善中', ARCHIVE_REVIEW: '待归档复核', CLOSED: '已结案',
  OPEN: '待完成', PENDING: '待处理', COMPLETED: '待验证', SUBMITTED: '待验证',
  VERIFIED: '已验证', REJECTED: '退回改善',
  DRAFT: '草稿', PUBLISHED: '已发布', WITHDRAWN: '已撤回', ARCHIVED: '已归档',
  QUEUED: '待索引', RUNNING: '索引中', READY: '已就绪', FAILED: '失败',
  SKIPPED: '未索引', INDEXING: '索引中', NOT_INDEXED: '未索引', DISABLED: '已停用',
  ACTIVE: '启用', INACTIVE: '停用'
}

export const kindLabels = { COMPLAINT: '客诉', INTERNAL: '内部异常' }
export const resourceLabels = { PRODUCT: '产品', ORDER: '订单', WORK_ORDER: '生产工单', BATCH: '批次' }
export const scopeLabels = { OWN: '本人提交或参与', DEPARTMENT: '本部门', ALL: '全厂', NONE: '无' }

export function errorMessage(error) {
  return error instanceof TypeError ? '暂时无法连接到服务，请检查网络后重试。' : (error?.message ?? '操作失败，请重试。')
}
