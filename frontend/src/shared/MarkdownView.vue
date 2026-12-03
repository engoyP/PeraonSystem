<script setup>
import { computed } from 'vue'

const props = defineProps({
  content: { type: String, default: '' }
})
const emit = defineEmits(['cite'])

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function renderInline(raw) {
  let text = escapeHtml(raw)
  // inline code
  text = text.replace(/`([^`]+)`/g, '<code class="md-inline-code">$1</code>')
  // bold
  text = text.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  // italic (avoid matching inside strong or list markers)
  text = text.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>')
  // citations like [1]
  text = text.replace(/\[(\d+)\]/g, '<button type="button" class="md-cite" data-cite="$1">[$1]</button>')
  return text
}

function isTableDivider(line) {
  return /^\s*\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?\s*$/.test(line)
}

function splitTableRow(line) {
  let s = line.trim()
  if (s.startsWith('|')) s = s.slice(1)
  if (s.endsWith('|')) s = s.slice(0, -1)
  return s.split('|').map(cell => cell.trim())
}

function renderMarkdown(md) {
  if (!md) return ''
  const lines = String(md).replace(/\r\n/g, '\n').split('\n')
  const out = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]

    // Fenced code block
    if (/^\s*```/.test(line)) {
      const lang = line.trim().slice(3).trim()
      const codeLines = []
      i++
      while (i < lines.length && !/^\s*```/.test(lines[i])) {
        codeLines.push(lines[i])
        i++
      }
      i++ // skip closing fence
      const langLabel = lang ? `<div class="md-code-lang">${escapeHtml(lang)}</div>` : ''
      out.push(`<div class="md-code-block">${langLabel}<pre><code>${escapeHtml(codeLines.join('\n'))}</code></pre></div>`)
      continue
    }

    // Blank line
    if (!line.trim()) {
      i++
      continue
    }

    // Horizontal rule
    if (/^\s*(?:---+|___+|\*\*\*+)\s*$/.test(line)) {
      out.push('<hr class="md-hr" />')
      i++
      continue
    }

    // Heading
    const headingMatch = line.match(/^\s*(#{1,4})\s+(.+)$/)
    if (headingMatch) {
      const level = headingMatch[1].length
      out.push(`<h${level} class="md-h${level}">${renderInline(headingMatch[2].trim())}</h${level}>`)
      i++
      continue
    }

    // Blockquote
    if (/^\s*>\s?/.test(line)) {
      const quoteLines = []
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        quoteLines.push(lines[i].replace(/^\s*>\s?/, ''))
        i++
      }
      out.push(`<blockquote class="md-quote">${quoteLines.map(renderInline).join('<br />')}</blockquote>`)
      continue
    }

    // Table
    if (line.includes('|') && i + 1 < lines.length && isTableDivider(lines[i + 1])) {
      const headers = splitTableRow(line)
      const aligns = splitTableRow(lines[i + 1]).map(cell => {
        const left = cell.startsWith(':')
        const right = cell.endsWith(':')
        if (left && right) return 'center'
        if (right) return 'right'
        return 'left'
      })
      i += 2
      const rows = []
      while (i < lines.length && lines[i].trim() && lines[i].includes('|')) {
        rows.push(splitTableRow(lines[i]))
        i++
      }
      const thead = headers.map((h, idx) =>
        `<th style="text-align:${aligns[idx] || 'left'}">${renderInline(h)}</th>`
      ).join('')
      const tbody = rows.map(row =>
        '<tr>' + headers.map((_, idx) =>
          `<td style="text-align:${aligns[idx] || 'left'}">${renderInline(row[idx] ?? '')}</td>`
        ).join('') + '</tr>'
      ).join('')
      out.push(`<div class="md-table-wrap"><table class="md-table"><thead><tr>${thead}</tr></thead><tbody>${tbody}</tbody></table></div>`)
      continue
    }

    // Unordered list
    if (/^\s*[-*+]\s+/.test(line)) {
      const items = []
      while (i < lines.length && /^\s*[-*+]\s+/.test(lines[i])) {
        items.push(`<li>${renderInline(lines[i].replace(/^\s*[-*+]\s+/, ''))}</li>`)
        i++
      }
      out.push(`<ul class="md-ul">${items.join('')}</ul>`)
      continue
    }

    // Ordered list
    if (/^\s*\d+\.\s+/.test(line)) {
      const items = []
      while (i < lines.length && /^\s*\d+\.\s+/.test(lines[i])) {
        items.push(`<li>${renderInline(lines[i].replace(/^\s*\d+\.\s+/, ''))}</li>`)
        i++
      }
      out.push(`<ol class="md-ol">${items.join('')}</ol>`)
      continue
    }

    // Paragraph (collect consecutive plain lines)
    const para = []
    while (
      i < lines.length &&
      lines[i].trim() &&
      !/^\s*(#{1,4}\s+|```|>\s?|[-*+]\s+|\d+\.\s+|(?:---+|___+|\*\*\*+)\s*$)/.test(lines[i]) &&
      !(lines[i].includes('|') && i + 1 < lines.length && isTableDivider(lines[i + 1]))
    ) {
      para.push(renderInline(lines[i]))
      i++
    }
    out.push(`<p class="md-p">${para.join('<br />')}</p>`)
  }

  return out.join('\n')
}

const html = computed(() => renderMarkdown(props.content))

function onClick(e) {
  const btn = e.target?.closest?.('[data-cite]')
  if (btn) {
    const num = Number(btn.getAttribute('data-cite'))
    if (num) emit('cite', num)
  }
}
</script>

<template>
  <div class="md-root" v-html="html" @click="onClick"></div>
</template>

<style scoped>
.md-root {
  font-size: 13.5px;
  line-height: 1.72;
  color: var(--ink-900, #0F1115);
  word-break: break-word;
}
.md-root :deep(.md-h1) {
  font-size: 18px;
  font-weight: 600;
  margin: 4px 0 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--line, #E4E7EC);
  color: var(--ink-900, #0F1115);
}
.md-root :deep(.md-h2) {
  font-size: 15px;
  font-weight: 600;
  margin: 18px 0 8px;
  padding-left: 8px;
  border-left: 3px solid var(--brand, #1F4FD8);
  color: var(--ink-900, #0F1115);
}
.md-root :deep(.md-h3) {
  font-size: 14px;
  font-weight: 600;
  margin: 14px 0 6px;
  color: var(--ink-900, #0F1115);
}
.md-root :deep(.md-h4) {
  font-size: 13.5px;
  font-weight: 600;
  margin: 10px 0 4px;
  color: var(--ink-700, #344054);
}
.md-root :deep(.md-p) {
  margin: 0 0 10px;
}
.md-root :deep(.md-p:last-child) {
  margin-bottom: 0;
}
.md-root :deep(.md-ul),
.md-root :deep(.md-ol) {
  margin: 6px 0 12px;
  padding-left: 20px;
}
.md-root :deep(li) {
  margin: 4px 0;
}
.md-root :deep(strong) {
  font-weight: 600;
  color: var(--ink-900, #0F1115);
}
.md-root :deep(.md-quote) {
  margin: 10px 0 12px;
  padding: 8px 12px;
  border-left: 3px solid var(--line-strong, #CBD5E1);
  background: var(--bg, #F7F8FA);
  color: var(--ink-700, #475467);
  border-radius: 0 6px 6px 0;
  font-size: 13px;
}
.md-root :deep(.md-hr) {
  border: 0;
  border-top: 1px solid var(--line, #E4E7EC);
  margin: 14px 0;
}
.md-root :deep(.md-table-wrap) {
  margin: 10px 0 14px;
  overflow-x: auto;
  border: 1px solid var(--line, #E4E7EC);
  border-radius: 6px;
}
.md-root :deep(.md-table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
}
.md-root :deep(.md-table th) {
  background: var(--bg, #F7F8FA);
  color: var(--ink-700, #344054);
  font-weight: 600;
  padding: 8px 10px;
  border-bottom: 1px solid var(--line, #E4E7EC);
  white-space: nowrap;
}
.md-root :deep(.md-table td) {
  padding: 7px 10px;
  border-bottom: 1px solid var(--line-subtle, #F0F2F5);
  color: var(--ink-900, #101828);
}
.md-root :deep(.md-table tbody tr:last-child td) {
  border-bottom: none;
}
.md-root :deep(.md-table tbody tr:hover td) {
  background: var(--surface-hover, #F9FAFB);
}
.md-root :deep(.md-inline-code) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--bg, #F2F4F7);
  border: 1px solid var(--line, #E4E7EC);
  color: #1D2939;
}
.md-root :deep(.md-code-block) {
  margin: 10px 0 12px;
  border: 1px solid var(--line, #E4E7EC);
  border-radius: 6px;
  background: #F8FAFC;
  overflow: hidden;
}
.md-root :deep(.md-code-lang) {
  font-size: 11px;
  color: var(--ink-500, #667085);
  padding: 4px 10px;
  border-bottom: 1px solid var(--line, #E4E7EC);
  background: #F2F4F7;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.md-root :deep(.md-code-block pre) {
  margin: 0;
  padding: 10px 12px;
  overflow-x: auto;
  font-size: 12px;
  line-height: 1.6;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.md-root :deep(.md-cite) {
  display: inline-flex;
  align-items: center;
  padding: 0 4px;
  margin: 0 1px;
  border: 1px solid var(--line, #E4E7EC);
  border-radius: 3px;
  background: var(--brand-soft, #EEF4FF);
  color: var(--brand, #1F4FD8);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  vertical-align: baseline;
}
.md-root :deep(.md-cite:hover) {
  border-color: var(--brand, #1F4FD8);
}
</style>
