import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';

const base = new URL(process.env.PLATFORM_URL || 'http://localhost:8088');
const adminPassword = process.env.PLATFORM_ADMIN_PASSWORD;
const demoPassword = process.env.PLATFORM_DEMO_PASSWORD;
const adminUsername = process.env.PLATFORM_ADMIN_USERNAME || 'admin';
assert(adminPassword && demoPassword, '请设置 PLATFORM_ADMIN_PASSWORD、PLATFORM_DEMO_PASSWORD 并启用示例账号');

const tag = `E2E-${randomUUID().slice(0, 12).toUpperCase()}`;
const code = `${tag}-PUMP`;
const otherCode = `${tag}-MOTOR`;
const date = (days) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' })
  .format(new Date(Date.now() + days * 86_400_000));

function client(name) {
  let cookie = '';
  return async function request(path, { method = 'GET', body, statuses, output, origin = base.origin } = {}) {
    const url = new URL(path, base);
    assert.equal(url.origin, base.origin, `拒绝访问非本站验收链接：${path}`);
    const headers = { Accept: output === 'text' && !path.startsWith('/api/') ? 'text/html' : 'application/json' };
    if (cookie) headers.Cookie = cookie;
    if (method !== 'GET') headers.Origin = origin;
    if (body !== undefined && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(body);
    }
    const response = await fetch(url, { method, body, headers, redirect: 'manual', signal: AbortSignal.timeout(45_000) });
    const setCookie = response.headers.get('set-cookie');
    if (setCookie) cookie = setCookie.split(';')[0];
    const allowed = statuses ?? [200, 201, 204];
    if (!allowed.includes(response.status)) {
      assert.fail(`${name} ${method} ${path}: HTTP ${response.status}, expected ${allowed.join('/')}, ${await response.text()}`);
    }
    if (response.status === 204) return null;
    if (output === 'response') return response;
    if (output === 'bytes') return Buffer.from(await response.arrayBuffer());
    if (output === 'text') return response.text();
    const result = await response.text();
    return result ? JSON.parse(result) : null;
  };
}

function post(request, path, body, statuses) {
  return request(path, { method: 'POST', body, statuses });
}

function file(name, data, type = 'text/plain') {
  const form = new FormData();
  form.set('file', new Blob([data], { type }), name);
  return form;
}

async function signIn(username, password = demoPassword) {
  const request = client(username);
  const response = await request('/api/session', { method: 'POST', body: { username, password }, output: 'response' });
  assert.match(response.headers.get('set-cookie') || '', /;\s*HttpOnly\b/i);
  assert.match(response.headers.get('set-cookie') || '', /;\s*SameSite=Strict\b/i);
  const actor = await response.json();
  assert.equal(actor.username, username);
  assert.equal((await request('/api/session')).id, actor.id);
  return { request, actor };
}

const anonymous = client('anonymous');
await anonymous('/api/session', { statuses: [401] });
const [admin, sales, production, quality, quality2, supervisor, docAdmin] = await Promise.all([
  signIn(adminUsername, adminPassword), signIn('sales'), signIn('production'), signIn('quality'), signIn('quality2'),
  signIn('supervisor'), signIn('document-admin'),
]);

assert(admin.actor.permissions.includes('admin.identity'));
assert(!admin.actor.permissions.includes('quality.read'));
assert.equal(admin.actor.scope, 'NONE');
assert.equal(supervisor.actor.scope, 'DEPARTMENT');
assert.equal(quality.actor.scope, 'ALL');
const users = await admin.request('/api/admin/users');
assert(users.some((user) => user.id === sales.actor.id && user.roleIds.length > 0));
const testDepartment = await post(admin.request, '/api/admin/departments', {
  code: tag, name: `${tag} 测试部门`, active: true,
});
const testRole = await post(admin.request, '/api/admin/roles', {
  code: tag.toLowerCase(), name: `${tag} 测试角色`, scope: 'OWN', permissions: ['quality.read'],
});
const testAccountInput = {
  username: tag.toLowerCase(), displayName: `${tag} 测试用户`, departmentId: testDepartment.id,
  roleIds: [testRole.id], active: true,
};
const testUser = await post(admin.request, '/api/admin/users', { ...testAccountInput, password: demoPassword });
const testSession = await signIn(testUser.username);
assert.equal(testSession.actor.scope, 'OWN');
await admin.request(`/api/admin/users/${testUser.id}`, { method: 'PUT', body: { ...testAccountInput, active: false } });
await testSession.request('/api/session', { statuses: [401] });
await post(anonymous, '/api/session', { username: testUser.username, password: demoPassword }, [401]);
await sales.request('/api/admin/users', { statuses: [403] });
await admin.request('/api/quality/tickets', { statuses: [403] });
await docAdmin.request('/api/admin/users', { statuses: [403] });
await admin.request('/api/admin/documents', { statuses: [403] });
await admin.request('/api/analytics', { statuses: [403] });
await sales.request('/api/session', { method: 'DELETE', origin: 'https://different.invalid', statuses: [403] });
assert.equal((await sales.request('/api/session')).id, sales.actor.id);
for (const path of ['/app/', '/admin/']) {
  const page = await anonymous(path, { output: 'text' });
  assert.match(page, /<html\b/i);
}
console.log('✓ 双端入口、登录与跨端权限');

const csv = (productName) => [
  'source,type,externalId,code,name,productExternalId,orderExternalId,workOrderExternalId',
  `${tag},BATCH,batch,${tag}-B001,测试批次,product,order,work`,
  `${tag},WORK_ORDER,work,${tag}-W001,测试生产工单,product,order,`,
  `${tag},ORDER,order,${tag}-O001,测试订单,product,,`,
  `${tag},PRODUCT,product,${code},${productName},,,`,
  `${tag},ORDER,missing,${tag}-ERR,错误的物料关系,missing,,`,
].join('\n');
const importBatch = (name) => post(admin.request, '/api/admin/masterdata/import', file('references.csv', csv(name), 'text/csv'));
const firstImport = await importBatch(`${tag} 泵头`);
assert.deepEqual([firstImport.inserted, firstImport.updated, firstImport.errors.length], [4, 0, 1]);
assert.equal(firstImport.errors[0].row, 6);
const loadRefs = () => admin.request(`/api/admin/masterdata?search=${tag}`);
const refs = Object.fromEntries((await loadRefs()).map((item) => [item.type, item]));
assert.equal(refs.BATCH.productId, refs.PRODUCT.id);
assert.equal(refs.BATCH.orderId, refs.ORDER.id);
assert.equal(refs.BATCH.workOrderId, refs.WORK_ORDER.id);
const productName = `${tag} 泵头`;
const secondImport = await importBatch(`${productName}（规格复核）`);
assert.deepEqual([secondImport.inserted, secondImport.updated, secondImport.errors.length], [0, 4, 1]);
const refreshedRefs = Object.fromEntries((await loadRefs()).map((item) => [item.type, item]));
for (const kind of Object.keys(refs)) assert.equal(refs[kind].id, refreshedRefs[kind].id);
assert.equal(refreshedRefs.PRODUCT.name, `${productName}（规格复核）`);
await sales.request('/api/admin/masterdata/import', { method: 'POST', body: file('references.csv', csv('泵头')), statuses: [403] });
console.log('✓ 数据导入、逐行校验、稳定关联和重导');

const docCode = `${tag}-SOP`;
const document = await post(docAdmin.request, '/api/admin/documents', {
  code: docCode, title: `${tag} 泵头尺寸检验标准`, category: 'SOP', departmentId: null,
});
const uploadVersion = (text) => post(docAdmin.request, `/api/admin/documents/${document.id}/versions`, file('inspection.txt', text));
const publish = (id) => post(docAdmin.request, `/api/admin/document-versions/${id}/publish`, undefined, [204]);
const versionOneText = `${docCode} 泵头尺寸检验标准。第一版：在恒温环境使用通止规，记录首检测量值。`;
const v1 = await uploadVersion(versionOneText);
assert(!(await sales.request('/api/documents')).some((row) => row.id === document.id));
await sales.request(`/api/document-versions/${v1.id}/download`, { statuses: [404] });
await publish(v1.id);
assert.equal(await sales.request(`/api/document-versions/${v1.id}/download`, { output: 'text' }), versionOneText);

const baseTicket = { categoryCode: 'DIMENSION', severityCode: 'GENERAL', assigneeId: quality.actor.id };
const tickets = '/api/quality/tickets';
const complaint = await post(sales.request, tickets, {
  ...baseTicket, kind: 'COMPLAINT', title: `${tag} 泵头尺寸客诉`, description: '客户检验发现三件泵头配合尺寸偏大',
  customer: '示例客户 A', productRefId: refs.PRODUCT.id, orderRefId: refs.ORDER.id,
  workOrderRefId: refs.WORK_ORDER.id, batchRefId: refs.BATCH.id,
  specification: 'BT-01', customerContact: '客户质检员', feedbackChannel: '微信',
  inspectionQuantity: 100, defectiveQuantity: 3,
  problems: [{ categories: ['DIMENSION', 'APPEARANCE'], description: '客户检验发现三件泵头配合尺寸偏大' },
    { categories: ['OTHER'], otherCategory: '包装标识缺失', description: '外箱缺少批次标签' }],
});
const complaintUrl = `${tickets}/${complaint.id}`;
assert.equal(complaint.status, 'WAITING_ACCEPTANCE');
assert.equal(complaint.productCode, code);
assert.equal(complaint.orderRefId, refs.ORDER.id);
assert.equal(complaint.defectRate, 3);
assert.equal(complaint.problems.length, 2);
assert.equal(complaint.problems[1].otherCategory, '包装标识缺失');
await post(sales.request, tickets, {
  ...baseTicket, kind: 'COMPLAINT', title: '数量边界校验', customer: '示例客户',
  inspectionQuantity: 3, defectiveQuantity: 4, problems: complaint.problems
}, [400]);
assert((await sales.request(tickets + '?category=APPEARANCE')).some(row => row.id === complaint.id));
assert((await sales.request(tickets + '?search=' + encodeURIComponent('外箱缺少批次标签'))).some(row => row.id === complaint.id));
await admin.request(complaintUrl, { statuses: [403] });
await production.request(complaintUrl, { statuses: [404] });
const evidenceText = `${tag} 客户检验记录，示例附件。`;
const attachment = await post(sales.request, `${complaintUrl}/files`, file('customer-evidence.txt', evidenceText));
assert.equal(await quality.request(`/api/files/${attachment.id}/download`, { output: 'text' }), evidenceText);
await production.request(`/api/files/${attachment.id}/download`, { statuses: [404] });
await admin.request(`/api/files/${attachment.id}/download`, { statuses: [403] });

const action = (person, url, name, fields = {}, statuses) => post(person.request, `${url}/actions`, { action: name, ...fields }, statuses);
const measure = (person, url, id, name, fields = {}, statuses) => action(person, `${url}/measures/${id}`, name, fields, statuses);
const accepted = await action(quality, complaintUrl, 'ACCEPT');
assert.equal(accepted.status, 'CONFIRMATION');
assert.match(accepted.number, /^YC-\d{4}-\d{4,}$/);
await sales.request(complaintUrl + '/feedback', { method: 'PUT', body: complaint, statuses: [403] });
await post(quality.request, `${complaintUrl}/documents`, { versionId: v1.id }, [204]);
const confirmed = await action(quality, complaintUrl, 'CONFIRM', {
  containment: '暂时隔离同批泵头，并复测库存。', containmentOwnerId: sales.actor.id, containmentDueDate: date(0)
});
assert.equal(confirmed.containmentOwnerId, sales.actor.id);
await action(quality, complaintUrl, 'ASSIGN_RESPONSIBILITY', { responsibility: '生产部复查夹具', lossAmount: 120.5 });
const afterMeasure = await post(quality.request, `${complaintUrl}/measures`, {
  description: '校准夹具并复测连续三件', responsibleId: sales.actor.id, dueDate: date(2),
});
const complaintMeasure = afterMeasure.measures[0].id;
await action(quality, complaintUrl, 'SUBMIT_ARCHIVE', { rootCause: '夹具校准偏差' }, [409]);
await measure(sales, complaintUrl, complaintMeasure, 'COMPLETE', { evidence: '校准后连续三件复测符合检验标准。' });
await measure(quality, complaintUrl, complaintMeasure, 'VERIFY', { note: '复核测量数据，结果通过。' });
const archive = await action(quality, complaintUrl, 'SUBMIT_ARCHIVE', { rootCause: '夹具校准偏差' });
assert.equal(archive.status, 'ARCHIVE_REVIEW');
assert.equal(archive.lossAmount, 120.5);
const closed = await action(quality, complaintUrl, 'CLOSE', { note: '所有整改项已验证' });
assert.equal(closed.status, 'CLOSED');
assert.equal(closed.measures[0].status, 'VERIFIED');
assert(closed.events.some((entry) => entry.action === 'MEASURE_VERIFY'));
const exportUrl = `${complaintUrl}/export.xlsx`;
const exported = await quality.request(exportUrl, { output: 'response' });
assert.match(exported.headers.get('content-type') || '', /spreadsheetml/);
assert.match(exported.headers.get('content-disposition') || '', /attachment/);
assert.deepEqual(Buffer.from(await exported.arrayBuffer()).subarray(0, 4), Buffer.from([0x50, 0x4b, 0x03, 0x04]));
await sales.request(exportUrl, { statuses: [403] });
await admin.request(exportUrl, { statuses: [403] });
await action(quality, complaintUrl, 'PUBLISH_CASE', { caseSummary: `${tag} 泵头尺寸异常，夹具校准后复检通过。` });
console.log('✓ 客诉全流程、资料引用、附件授权、效果复核及 Excel 导出');

const internal = await post(production.request, tickets, {
  ...baseTicket, kind: 'INTERNAL', title: `${tag} 电机装配异常`, description: '例行首检发现尺寸异常',
  workshopCode: 'ASSEMBLY', productCode: otherCode, batchCode: `${tag}-UNMATCHED`,
});
const internalUrl = `${tickets}/${internal.id}`;
assert.equal(internal.batchCode, `${tag}-UNMATCHED`);
assert.equal(internal.batchRefId, null);
await supervisor.request(internalUrl, { statuses: [404] });
const edited = await production.request(internalUrl + '/feedback', { method: 'PUT', body: {
  ...internal, specification: 'DJ-01', problems: [{ categories: ['DIMENSION'], description: internal.description }]
}});
assert.equal(edited.status, 'WAITING_ACCEPTANCE');
assert.equal(edited.specification, 'DJ-01');
const acceptedInternal = await action(quality, internalUrl, 'ACCEPT');
const supplement = await action(quality, internalUrl, 'REQUEST_SUPPLEMENT', { note: '请补充工位和测量值' });
assert.equal(supplement.status, 'SUPPLEMENT');
const workbench = await production.request('/api/quality/workbench');
assert(workbench.counts.pendingSupplement >= 1 && workbench.tickets.some((item) => item.id === internal.id));
const resubmitted = await production.request(internalUrl + '/feedback', { method: 'PUT', body: {
  ...edited, problems: [{ categories: ['DIMENSION'], description: '2 号工位，连续 2 件测量值偏离设定值' }]
}});
assert.equal(resubmitted.status, 'CONFIRMATION');
assert.equal(resubmitted.number, acceptedInternal.number);
const reassigned = await action(quality, internalUrl, 'REASSIGN', { assigneeId: quality2.actor.id, note: '由晚班品质交接处理' });
assert.equal(reassigned.assigneeId, quality2.actor.id);
assert.equal(reassigned.number, acceptedInternal.number);
await action(quality, internalUrl, 'CONFIRM', { containment: '已隔离' }, [409]);
await action(quality2, internalUrl, 'CONFIRM', { containment: '已将异常件移至待检区。' });
await action(quality2, internalUrl, 'ASSIGN_RESPONSIBILITY', { responsibility: '装配班组', rootCause: '定位零件松动' });
const internalWithMeasure = await post(quality2.request, `${internalUrl}/measures`, {
  description: '更换定位零件并复测', responsibleId: production.actor.id, dueDate: date(2),
});
const internalMeasure = internalWithMeasure.measures[0].id;
await measure(production, internalUrl, internalMeasure, 'COMPLETE', { evidence: '已更换零件，仅记录单件。' });
const rejected = await measure(quality2, internalUrl, internalMeasure, 'REJECT', { note: '请补充三件连续复检数据。' });
assert.equal(rejected.measures[0].status, 'REJECTED');
await measure(production, internalUrl, internalMeasure, 'COMPLETE', { evidence: '三件连续复检均满足标准。' });
await measure(quality2, internalUrl, internalMeasure, 'VERIFY', { note: '抽查原记录无误。' });
await action(quality2, internalUrl, 'SUBMIT_ARCHIVE', { rootCause: '定位零件松动' });
await action(quality2, internalUrl, 'BACK_TO_IMPROVEMENT');
await action(quality2, internalUrl, 'SUBMIT_ARCHIVE', { rootCause: '定位零件松动' });
await action(quality2, internalUrl, 'CLOSE');
const external = await post(production.request, tickets, {
  ...baseTicket, kind: 'INTERNAL', title: `${tag} 外部责任核验`, workshopCode: 'ASSEMBLY',
  problems: [{ categories: ['FUNCTION'], description: '工装由外部客户提供' }],
});
const externalUrl = `${tickets}/${external.id}`;
await action(quality, externalUrl, 'ACCEPT');
await action(quality, externalUrl, 'OUTSIDE_RESPONSIBILITY', {}, [400]);
assert.equal((await action(quality, externalUrl, 'OUTSIDE_RESPONSIBILITY', { note: '经核对为客户工装偏差' })).status, 'ARCHIVE_REVIEW');
assert.equal((await action(quality, externalUrl, 'BACK_TO_CONFIRMATION')).status, 'CONFIRMATION');
await action(quality, externalUrl, 'OUTSIDE_RESPONSIBILITY', { note: '经核对为客户工装偏差' });
assert.equal((await action(quality, externalUrl, 'CLOSE')).status, 'CLOSED');
console.log('✓ 内部异常补资料、改派、退回复核及再次结案');

const versionTwoText = `${docCode} 泵头尺寸检验标准。第二版：先校准量具，再用专用治具复核泵头配合尺寸。`;
const v2 = await uploadVersion(versionTwoText);
await publish(v2.id);
assert.equal((await sales.request('/api/documents')).find((item) => item.id === document.id).versionId, v2.id);
assert.equal((await quality.request(`${complaintUrl}/documents`)).find((item) => item.id === document.id).versionId, v1.id);
assert.equal(await sales.request(`/api/document-versions/${v1.id}/download`, { output: 'text' }), versionOneText);
assert.equal(await sales.request(`/api/document-versions/${v2.id}/download`, { output: 'text' }), versionTwoText);
console.log('✓ SOP 换版与历史工单原版本追溯');

const metricsFilter = { from: date(-29), to: date(0), product: code, category: 'DIMENSION' };
const query = new URLSearchParams(metricsFilter).toString();
const metrics = await supervisor.request(`/api/analytics?${query}`);
assert.equal(metrics.total, 1);
assert.equal(metrics.closed, 1);
assert.match(metrics.note, /缺少同期完整检验数量/);
assert.equal(metrics.byCategory.reduce((sum, category) => sum + category.count, 0), 1);
const filtered = await supervisor.request(`${tickets}?${query}`);
assert.deepEqual(filtered.map((ticket) => ticket.id), [complaint.id]);
const aiMetrics = await post(supervisor.request, '/api/ai/ask', {
  ...metricsFilter, question: '近 30 天泵头尺寸异常有多少？', mode: 'METRICS',
});
assert.equal(aiMetrics.metrics.total, metrics.total);
assert.equal(aiMetrics.metrics.detailsHref, metrics.detailsHref);
const naturalQuestion = await post(supervisor.request, '/api/ai/ask', {
  question: `近 30 天 ${productName}尺寸异常有多少，之前怎么处理？`, mode: 'BOTH',
});
const nameQuery = new URLSearchParams({ ...metricsFilter, product: productName }).toString();
assert.equal(naturalQuestion.metrics.filters.product, productName);
assert.equal(naturalQuestion.metrics.filters.category, metricsFilter.category);
assert.deepEqual(naturalQuestion.metrics, await supervisor.request(`/api/analytics?${nameQuery}`));
assert.equal(naturalQuestion.metrics.total, 1);
assert.deepEqual((await supervisor.request(`${tickets}?${nameQuery}`)).map((ticket) => ticket.id), [complaint.id]);
await post(admin.request, '/api/ai/ask', { question: '近 30 天异常有多少？', mode: 'METRICS' }, [403]);

const question = `${docCode} 泵头尺寸检验标准如何校准量具？`;
const ask = (person, mode = 'KNOWLEDGE', q = question) => post(person.request, '/api/ai/ask', {
  question: q, mode, ...(mode === 'BOTH' ? metricsFilter : {}),
});
let indexEntry;
for (let attempt = 0; attempt < 45; attempt++) {
  indexEntry = (await docAdmin.request('/api/admin/knowledge')).find((entry) => entry.id === v2.id);
  if (['READY', 'FAILED', 'SKIPPED'].includes(indexEntry?.indexState)) break;
  await delay(1_000);
}
assert.equal(indexEntry?.indexState, 'READY', `SOP 索引失败：${JSON.stringify(indexEntry)}`);
const indexed = await ask(supervisor, 'BOTH');
assert.equal(indexed.metrics.total, metrics.total);
assert(indexed.citations.some((citation) => citation.href.endsWith(`/${v2.id}/download`) && citation.version != null),
  '发布的 SOP 新版应在知识问答中返回来源');
assert(!indexed.citations.some((citation) => citation.href.endsWith(`/${v1.id}/download`)), '知识问答不引用归档旧版');
const caseQuestion = `${tag} 泵头尺寸异常，如何改善夹具校准？`;
const complaintHref = `/app/quality/${complaint.id}`;
const similarCase = await ask(supervisor, 'KNOWLEDGE', caseQuestion);
assert(similarCase.citations.some((citation) => citation.href === complaintHref), '主管能查询已发布且授权的结案案例');
const restricted = await ask(production, 'KNOWLEDGE', caseQuestion);
assert(!restricted.citations.some((citation) => citation.href === complaintHref), '无工单权限的生产人员看不到客诉案例');
if (process.env.PLATFORM_EXPECT_AI_GENERATED !== undefined) {
  assert.equal(indexed.generated, process.env.PLATFORM_EXPECT_AI_GENERATED === 'true');
}
await docAdmin.request(`/api/admin/documents/${document.id}/scope`, {
  method: 'PUT', body: { departmentId: production.actor.departmentId },
});
const afterRevoke = await ask(supervisor);
assert(!afterRevoke.citations.some((citation) => citation.href.endsWith(`/${v2.id}/download`)));
await supervisor.request(`/api/document-versions/${v2.id}/download`, { statuses: [404] });
assert.equal(await quality.request(`/api/document-versions/${v2.id}/download`, { output: 'text' }), versionTwoText);
assert((await ask(production)).citations.some((citation) => citation.href.endsWith(`/${v2.id}/download`)));
await post(docAdmin.request, `/api/admin/document-versions/${v2.id}/withdraw`, undefined, [204]);
const afterWithdraw = await ask(production);
assert(!afterWithdraw.citations.some((citation) => citation.href.endsWith(`/${v2.id}/download`)));
await production.request(`/api/document-versions/${v2.id}/download`, { statuses: [404] });
console.log(`✓ 看板与 AI 指标一致、知识引用及即时撤权（${indexed.generated ? '模型生成' : '本地检索与指标模板'}）`);

const audit = await admin.request('/api/admin/audit?limit=200');
assert(audit.some((entry) => entry.action === 'DOCUMENT_PUBLISH' && entry.entityId === String(v2.id)));
assert(audit.some((entry) => entry.action === 'MASTERDATA_IMPORT'));
await sales.request('/api/session', { method: 'DELETE', statuses: [204] });
await sales.request('/api/session', { statuses: [401] });
console.log(`✓ 审计与退出，验收样例 ${tag}`);
