<script setup>
defineProps({
  answer: Object,
  busy: Boolean,
  highlightedCitation: { type: Number, default: null }
})
const safeHref = href => typeof href === 'string' && /^\/(?:api|app)\//.test(href)
</script>

<template>
  <div class="form-stack">
    <p v-if="busy && !answer" class="muted" style="font-size: 12px" role="status">正在查询来源…</p>
    <p v-else-if="!answer?.metrics && !answer?.citations?.length" class="muted" style="font-size: 12px">
      {{ answer ? '这条回复没有可展示的来源。' : '发送问题后，可在这里查看引用资料和指标明细。' }}
    </p>
    <section v-if="answer?.metrics" class="form-stack">
      <strong style="font-size: 12px; color: var(--ink-700)">指标结果</strong>
      <p class="muted num" style="font-size: 12px; white-space: pre-wrap">{{ answer.metrics.from }} 至 {{ answer.metrics.to }}<br />{{ answer.metrics.filters?.product || '全部产品' }} · {{ answer.metrics.filters?.category || '全部分类' }}</p>
      <dl class="detail-grid" style="grid-template-columns: 1fr 1fr">
        <div class="detail-item"><dt>异常单数</dt><dd class="num">{{ answer.metrics.total }}</dd></div>
        <div class="detail-item"><dt>已结案</dt><dd class="num">{{ answer.metrics.closed }}</dd></div>
        <div class="detail-item"><dt>平均结案时长</dt><dd class="num">{{ answer.metrics.averageCloseHours == null ? '—' : answer.metrics.averageCloseHours + ' 小时' }}</dd></div>
        <div class="detail-item"><dt>逾期措施</dt><dd class="num">{{ answer.metrics.overdueMeasures }}</dd></div>
      </dl>
      <p v-if="answer.metrics.note" class="muted" style="font-size: 12px">{{ answer.metrics.note }}</p>
      <RouterLink v-if="safeHref(answer.metrics.detailsHref)" :to="answer.metrics.detailsHref" style="font-size: 12px">查看异常明细 →</RouterLink>
    </section>
    <section v-if="answer?.citations?.length" class="form-stack">
      <strong style="font-size: 12px; color: var(--ink-700)">引用资料与案例</strong>
      <div class="kv-list">
        <div
          v-for="(citation, index) in answer.citations"
          :key="index"
          class="kv-row citation-card"
          :class="{ highlighted: highlightedCitation === index + 1 }"
        >
          <div class="citation-head">
            <span class="citation-index num">[{{ index + 1 }}]</span>
            <RouterLink v-if="safeHref(citation.href) && citation.href.startsWith('/app/')" :to="citation.href" style="font-weight: 500">{{ citation.title }}</RouterLink>
            <a v-else-if="safeHref(citation.href)" :href="citation.href" style="font-weight: 500">{{ citation.title }}</a>
            <strong v-else>{{ citation.title || citation.source || '参考来源' }}</strong>
          </div>
          <span v-if="citation.heading || citation.headingPath || citation.version != null || citation.page || citation.pageNo" class="muted num" style="font-size: 12px">
            <template v-if="citation.heading || citation.headingPath">{{ citation.heading || citation.headingPath }}</template>
            <template v-if="citation.version != null"> · 版本 {{ citation.version }}</template>
            <template v-if="citation.page || citation.pageNo"> · 第 {{ citation.page || citation.pageNo }} 页</template>
          </span>
          <p v-if="citation.snippet || citation.excerpt" class="muted" style="font-size: 12px; white-space: pre-wrap; margin: 2px 0 0">{{ citation.snippet || citation.excerpt }}</p>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.citation-card {
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 8px;
  border-radius: var(--radius-sm);
  border: 1px solid transparent;
  transition: border-color 0.15s ease, background 0.15s ease;
}
.citation-card.highlighted {
  border-color: var(--brand);
  background: var(--brand-soft);
}
.citation-head {
  display: flex;
  align-items: baseline;
  gap: 6px;
}
.citation-index {
  font-size: 11px;
  font-weight: 600;
  color: var(--brand);
  flex-shrink: 0;
}
</style>
