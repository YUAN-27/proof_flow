<script setup>
import { computed, ref, watch } from 'vue'
import { listCases } from './caseApi.js'

const props = defineProps({
  credential: { type: [String, Object], required: true },
  states: { type: Object, required: true },
  selectedId: { type: String, default: null },
  revision: { type: Number, required: true },
  disabled: Boolean,
})
const emit = defineEmits(['select', 'selected-visible'])

const queueRoot = ref(null)

function focusSelection() {
  const heading = queueRoot.value?.querySelector('#queue-title')
  const selected = queueRoot.value?.querySelector('button[aria-current="true"]:not(:disabled)')
  const target = selected || heading
  target?.focus()
}

defineExpose({ focusSelection })

const pageSize = 25
const maxOffset = 1_000_000
const text = ref('')
const query = ref('')
const status = ref('OPEN')
const offset = ref(0)
const items = ref([])
const hasMore = ref(false)
const pending = ref(false)
const error = ref(false)
const refresh = ref(0)
const nextOffsetBlocked = computed(() => hasMore.value && offset.value + pageSize > maxOffset)
const updatedFormatter = new Intl.DateTimeFormat('zh-CN', {
  month: 'numeric',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
})

const badgeClasses = {
  OPEN: 'pf-badge--warning',
  IN_REVIEW: 'pf-badge--info',
  CLOSED: 'pf-badge--success',
}

function statusBadgeClass(value) {
  return badgeClasses[value] ?? 'pf-badge--neutral'
}

function formatUpdatedAt(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : updatedFormatter.format(date)
}

function nextPage() {
  if (hasMore.value && offset.value + pageSize <= maxOffset) {
    offset.value += pageSize
  }
}

function search() {
  offset.value = 0
  query.value = text.value.trim()
  refresh.value++
}

function clearFilters() {
  text.value = ''
  status.value = ''
  search()
}

function handleSearchEscape() {
  if (text.value) {
    text.value = ''
  }
}

watch(text, (value) => {
  if (!value.trim() && query.value) {
    offset.value = 0
    query.value = ''
  }
})

watch([() => props.credential, status, query, offset, () => props.revision, refresh], async (_, __, onCleanup) => {
  const request = new AbortController()
  onCleanup(() => request.abort())
  items.value = []
  hasMore.value = false
  error.value = false
  pending.value = true
  try {
    const page = await listCases(props.credential, {
      status: status.value, query: query.value, limit: pageSize, offset: offset.value, signal: request.signal,
    })
    if (request.signal.aborted) return
    if (!page.items.length && offset.value) {
      offset.value = Math.max(0, offset.value - pageSize)
      return
    }
    items.value = page.items
    hasMore.value = page.hasMore
  } catch {
    if (!request.signal.aborted) error.value = true
  } finally {
    if (!request.signal.aborted) pending.value = false
  }
}, { immediate: true })

watch([items, () => props.selectedId, pending, error], ([records, selectedId, isPending, hasError]) => {
  if (isPending || hasError || !selectedId) {
    emit('selected-visible', null)
    return
  }
  emit('selected-visible', records.some((item) => item.id === selectedId))
}, { immediate: true })
</script>

<template>
  <section ref="queueRoot" class="queue-section" aria-labelledby="queue-title">
    <div class="queue-top">
      <div class="queue-heading">
        <h3 id="queue-title" tabindex="-1">工单队列</h3>
        <button type="button" class="pf-btn-ghost queue-refresh" :disabled="pending" @click="refresh++">
          <svg class="pf-btn-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
            <path d="M13.2 8A5.2 5.2 0 1 1 11.7 4.35M13.2 2.8v2.7h-2.7" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          <span>刷新</span>
        </button>
      </div>
      <form class="filters" @submit.prevent="search">
        <div class="filter-row">
          <label for="queue-search" class="pf-sr-only">标题或工单 ID</label>
          <input
            id="queue-search"
            v-model="text"
            type="search"
            maxlength="200"
            spellcheck="false"
            placeholder="搜索标题或工单 ID…"
            @keydown.escape="handleSearchEscape"
          >
          <button type="submit" class="search-submit">搜索</button>
        </div>
        <div class="status-filter">
          <label for="queue-status">状态</label>
          <select id="queue-status" v-model="status" @change="offset = 0">
            <option value="">全部状态</option>
            <option v-for="(state, key) in states" :key="key" :value="key">{{ state.label }}</option>
          </select>
        </div>
      </form>
    </div>

    <div v-if="pending" class="queue-state" role="status">
      <p class="pf-muted">正在加载工单…</p>
    </div>
    <div v-else-if="error" class="queue-state" role="alert">
      <p class="pf-field-error">加载失败，请刷新重试。</p>
    </div>
    <div v-else-if="!items.length" class="queue-state" role="status">
      <template v-if="query || status">
        <p class="pf-muted">没有符合当前条件的工单。</p>
        <button type="button" class="clear-filters" @click="clearFilters">查看全部工单</button>
      </template>
      <p v-else class="pf-muted">暂无工单，可展开「+ 新建工单」创建。</p>
    </div>
    <ul v-else class="queue-list">
      <li v-for="item in items" :key="item.id">
        <button
          type="button"
          class="queue-item"
          :disabled="disabled"
          :aria-current="selectedId === item.id ? 'true' : undefined"
          @click="$emit('select', item.id)"
        >
          <span class="queue-item-title">{{ item.title }}</span>
          <span class="queue-item-meta">
            <span class="queue-item-id-wrap">
              <code class="pf-mono">{{ item.id.slice(0, 8) }}</code>
              <time v-if="item.updatedAt" class="pf-mono queue-item-time" :datetime="item.updatedAt">
                {{ formatUpdatedAt(item.updatedAt) }}
              </time>
            </span>
            <span class="pf-badge queue-item-badge" :class="statusBadgeClass(item.status)">
              {{ states[item.status]?.label ?? item.status }}
            </span>
          </span>
        </button>
      </li>
    </ul>

    <div v-if="offset || hasMore || nextOffsetBlocked" class="queue-footer">
      <nav v-if="offset || hasMore" class="pages" aria-label="工单分页">
        <button type="button" class="page-btn" :disabled="!offset || pending" @click="offset = Math.max(0, offset - pageSize)">上一页</button>
        <span class="pf-mono page-number">第 {{ offset / pageSize + 1 }} 页</span>
        <button type="button" class="page-btn" :disabled="!hasMore || nextOffsetBlocked || pending" @click="nextPage">下一页</button>
      </nav>
      <p v-if="nextOffsetBlocked" class="pf-muted page-limit-hint" role="status">已达分页上限，请使用搜索条件缩小范围。</p>
    </div>
  </section>
</template>

<style scoped>
.queue-section {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  min-width: 0;
}

.queue-top {
  flex: 0 0 auto;
  padding: var(--pf-space-3) var(--pf-space-4);
}

.queue-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
}

h3 {
  font-size: var(--pf-text-sm);
  font-weight: 600;
  color: var(--pf-text-primary);
  scroll-margin-block: 1.5rem;
}

.queue-refresh {
  min-height: 1.75rem;
  padding: 0.2rem 0.55rem;
  font-size: var(--pf-text-xs);
}

.filters {
  display: grid;
  gap: var(--pf-space-2);
  margin-top: var(--pf-space-2);
}

.filter-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--pf-space-2);
}

.filter-row input,
.status-filter select {
  padding: 0.375rem 0.6rem;
  font-size: var(--pf-text-sm);
}

.search-submit {
  min-height: 2rem;
  padding: 0.3rem 0.7rem;
  font-size: var(--pf-text-xs);
}

.status-filter {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: center;
  gap: var(--pf-space-2);
}

.status-filter label {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
  font-weight: 500;
  white-space: nowrap;
}

.queue-state {
  flex: 1 1 auto;
  display: grid;
  align-content: start;
  justify-items: start;
  gap: var(--pf-space-2);
  padding: var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
}

.clear-filters {
  min-height: 1.875rem;
  padding: 0.25rem 0.7rem;
  font-size: var(--pf-text-xs);
}

.queue-list {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  list-style: none;
  margin: 0;
  padding: 0;
  border-top: 1px solid var(--pf-divider-subtle);
}

.queue-list li {
  min-width: 0;
}

.queue-item {
  width: 100%;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  justify-content: stretch;
  justify-items: stretch;
  align-content: start;
  gap: 0.25rem;
  padding: 0.525rem 0.8rem 0.525rem 0.9rem;
  border: 0;
  border-bottom: 1px solid var(--pf-divider-subtle);
  border-radius: 0;
  background: transparent;
  color: var(--pf-text-primary);
  text-align: left;
  font-weight: 400;
  scroll-margin-block: 1.5rem;
}

.queue-item:not(:disabled):hover {
  background: var(--pf-bg-hover);
  border-color: var(--pf-divider-subtle);
}

.queue-item:not(:disabled):active {
  background: var(--pf-bg-active);
  border-color: var(--pf-divider-subtle);
}

.queue-item[aria-current='true'] {
  background: var(--pf-selected-bg);
  box-shadow: inset 3px 0 0 var(--pf-selected-bar);
}

.queue-item[aria-current='true']:not(:disabled):hover {
  background: var(--pf-selected-bg-hover);
  border-color: var(--pf-divider-subtle);
  box-shadow: inset 3px 0 0 var(--pf-selected-bar);
}

.queue-item[aria-current='true']:not(:disabled):active {
  background: var(--pf-selected-bg-hover);
  border-color: var(--pf-divider-subtle);
  box-shadow: inset 3px 0 0 var(--pf-selected-bar);
}

.queue-item:focus-visible {
  outline: 2px solid var(--pf-control-border-focus);
  outline-offset: -2px;
  border-radius: 0;
}

.queue-item:disabled {
  background: transparent;
  border-color: var(--pf-divider-subtle);
  color: var(--pf-disabled-text);
  opacity: 0.65;
  cursor: not-allowed;
}

.queue-item[aria-current='true']:disabled {
  background: var(--pf-selected-bg);
}

.queue-item-title {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
  text-wrap: pretty;
  font-size: var(--pf-text-sm);
  font-weight: 500;
  line-height: 1.38;
  letter-spacing: -0.005em;
  color: var(--pf-text-primary);
}

.queue-item[aria-current='true'] .queue-item-title {
  color: var(--pf-accent);
}

.queue-item-meta {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
  color: var(--pf-text-muted);
  font-size: var(--pf-text-xs);
}

.queue-item:not(:disabled):hover .queue-item-meta,
.queue-item:not(:disabled):active .queue-item-meta,
.queue-item[aria-current='true'] .queue-item-meta {
  color: var(--pf-text-secondary);
}

.queue-item-id-wrap {
  display: inline-flex;
  align-items: center;
  gap: var(--pf-space-2);
  min-width: 0;
}

.queue-item-time {
  color: inherit;
}

.queue-item-badge {
  padding: 0.05rem 0.425rem;
  font-weight: 500;
}

.queue-footer {
  flex: 0 0 auto;
  padding: var(--pf-space-2) var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
  background: var(--pf-bg-surface);
}

.pages {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
}

.page-btn {
  min-height: 1.875rem;
  padding: 0.25rem 0.65rem;
  font-size: var(--pf-text-xs);
}

.page-number {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
}

.page-limit-hint {
  margin-top: var(--pf-space-2);
}
</style>
