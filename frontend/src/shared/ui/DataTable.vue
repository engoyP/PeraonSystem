<script setup>
import { computed, ref, watch } from 'vue'
import UiIcon from '../UiIcon.vue'
import EmptyState from './EmptyState.vue'

/*
 columns: [{ key, label, sortable, width, minWidth, align: 'left'|'right'|'center', fixed: 'left'|'right',
             nowrap, hidden (default hidden in column config), format: (value, row) => string,
             sortValue: row => any, class }]
 Slots: cell-<key> { row, value, index }, empty, toolbar
*/
const props = defineProps({
  columns: { type: Array, required: true },
  rows: { type: Array, default: () => [] },
  rowKey: { type: [String, Function], default: 'id' },
  loading: Boolean,
  error: String,
  emptyTitle: { type: String, default: '暂无记录' },
  emptyDescription: String,
  sort: { type: Object, default: null }, // v-model:sort { key, order: 'asc'|'desc' }
  remoteSort: Boolean, // when true, rows are not sorted locally; listen to update:sort
  columnConfig: Boolean, // show column visibility menu
  storageKey: String, // persist visible columns in localStorage
  compact: Boolean,
  clickable: Boolean, // rows emit row-click and show pointer
  activeKey: [String, Number], // highlights a row
  ariaLabel: String,
  minWidth: { type: [Number, String], default: 640 }
})
const emit = defineEmits(['update:sort', 'row-click', 'retry'])
const localSort = ref(props.sort || { key: '', order: 'asc' })
watch(() => props.sort, value => { if (value) localSort.value = value })

const storedHidden = () => {
  if (!props.storageKey) return null
  try { return JSON.parse(localStorage.getItem('dt:' + props.storageKey)) } catch { return null }
}
const hidden = ref(new Set(storedHidden() ?? props.columns.filter(c => c.hidden).map(c => c.key)))
const menuOpen = ref(false)
const visibleColumns = computed(() => props.columns.filter(c => !hidden.value.has(c.key)))
function toggleColumn(key) {
  const next = new Set(hidden.value)
  next.has(key) ? next.delete(key) : next.add(key)
  if (props.columns.length - next.size < 1) return
  hidden.value = next
  if (props.storageKey) localStorage.setItem('dt:' + props.storageKey, JSON.stringify([...next]))
}

const keyOf = (row, index) => typeof props.rowKey === 'function' ? props.rowKey(row) : row[props.rowKey] ?? index
const sorted = computed(() => {
  const { key, order } = localSort.value
  if (props.remoteSort || !key) return props.rows
  const column = props.columns.find(c => c.key === key)
  const get = column?.sortValue || (row => row[key])
  const dir = order === 'desc' ? -1 : 1
  return [...props.rows].sort((a, b) => {
    const x = get(a), y = get(b)
    if (x == null && y == null) return 0
    if (x == null) return 1
    if (y == null) return -1
    if (typeof x === 'number' && typeof y === 'number') return (x - y) * dir
    return String(x).localeCompare(String(y), 'zh-CN', { numeric: true }) * dir
  })
})
function toggleSort(column) {
  if (!column.sortable) return
  const current = localSort.value
  const next = current.key !== column.key ? { key: column.key, order: 'asc' }
    : current.order === 'asc' ? { key: column.key, order: 'desc' } : { key: '', order: 'asc' }
  localSort.value = next
  emit('update:sort', next)
}
function cellStyle(column) {
  return { width: column.width ? column.width + (typeof column.width === 'number' ? 'px' : '') : undefined,
    minWidth: column.minWidth ? column.minWidth + 'px' : undefined, textAlign: column.align }
}
const display = (column, row) => column.format ? column.format(row[column.key], row) : (row[column.key] ?? '—')
</script>

<template>
  <div class="dt">
    <div v-if="columnConfig || $slots.toolbar" class="dt-toolbar">
      <slot name="toolbar" />
      <div v-if="columnConfig" class="dt-config">
        <button class="button button-ghost button-small" type="button" :aria-expanded="menuOpen" @click="menuOpen = !menuOpen"><UiIcon name="columns" :size="14" />列设置</button>
        <div v-if="menuOpen" class="dt-menu" @mouseleave="menuOpen = false">
          <label v-for="column in columns" :key="column.key" class="check-label"><input type="checkbox" :checked="!hidden.has(column.key)" @change="toggleColumn(column.key)" />{{ column.label }}</label>
        </div>
      </div>
    </div>
    <div v-if="loading && !rows.length" class="dt-state" role="status"><UiIcon name="loader" class="spin" :size="16" />正在加载</div>
    <EmptyState v-else-if="error" icon="alert" title="加载失败" :description="error"><button class="button button-secondary button-small" type="button" @click="emit('retry')">重试</button></EmptyState>
    <EmptyState v-else-if="!rows.length" :title="emptyTitle" :description="emptyDescription"><slot name="empty" /></EmptyState>
    <div v-else class="table-scroll" tabindex="0" role="region" :aria-label="ariaLabel">
      <table class="data-table" :class="{ compact, clickable }" :style="{ minWidth: typeof minWidth === 'number' ? minWidth + 'px' : minWidth }">
        <thead><tr>
          <th v-for="column in visibleColumns" :key="column.key" :style="cellStyle(column)"
            :class="[column.fixed && 'fixed-' + column.fixed, { sortable: column.sortable }]"
            :aria-sort="localSort.key === column.key ? (localSort.order === 'asc' ? 'ascending' : 'descending') : undefined"
            @click="toggleSort(column)">
            <span class="th-inner">{{ column.label }}<UiIcon v-if="column.sortable" :name="localSort.key !== column.key ? 'sort' : localSort.order === 'asc' ? 'sortUp' : 'sortDown'" :size="12" class="sort-icon" :class="{ on: localSort.key === column.key }" /></span>
          </th>
        </tr></thead>
        <tbody>
          <tr v-for="(row, index) in sorted" :key="keyOf(row, index)" :class="{ active: activeKey != null && keyOf(row, index) === activeKey }" @click="clickable && emit('row-click', row)">
            <td v-for="column in visibleColumns" :key="column.key" :style="{ textAlign: column.align }"
              :class="[column.fixed && 'fixed-' + column.fixed, column.class, { 'cell-nowrap': column.nowrap, num: column.align === 'right' }]">
              <slot :name="'cell-' + column.key" :row="row" :value="row[column.key]" :index="index">{{ display(column, row) }}</slot>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
