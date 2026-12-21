<script setup>
import { computed, ref, watch } from 'vue'
import Icon from '../ui/Icon.vue'
import StatusMark from '../ui/StatusMark.vue'
import { listCases } from './caseApi.js'

const props = defineProps({
  credential: { type: [String, Object], required: true },
  states: { type: Object, required: true },
  selectedId: { type: String, default: null },
  revision: { type: Number, required: true },
  archived: Boolean,
  disabled: Boolean,
})
defineEmits(['select'])

const queueRoot = ref(null)

function focusSelection(id) {
  const heading = queueRoot.value?.querySelector('#queue-title')
  const selected = Array.from(queueRoot.value?.querySelectorAll('[data-case]') || []).find(row => row.dataset.case === id)
  const target = selected || heading
  target?.focus()
}

defineExpose({ focusSelection, focusSearch: () => queueRoot.value.querySelector("input").focus() })

const pageSize = 25
const maxOffset = 1_000_000
const text = ref('')
const query = ref('')
const status = defineModel('status', { default: 'OPEN' })
watch(status, () => { offset.value = 0 }, { flush: 'sync' })
const offset = ref(0)
const items = ref([])
const hasMore = ref(false)
const pending = ref(false)
const error = ref(false)
const refresh = ref(0)
const nextOffsetBlocked = computed(() => hasMore.value && offset.value + pageSize > maxOffset)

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

watch([() => props.credential, status, () => props.archived, query, offset, () => props.revision, refresh], async (_, __, onCleanup) => {
  const request = new AbortController()
  onCleanup(() => request.abort())
  items.value = []
  hasMore.value = false
  error.value = false
  pending.value = true
  try {
    const page = await listCases(props.credential, {
      status: status.value, query: query.value, limit: pageSize, offset: offset.value,
      archived: props.archived, signal: request.signal,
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
</script>

<template>
  <section ref="queueRoot" class="workspace-type" aria-labelledby="queue-title">
    <div class="row heading">
      <h3 id="queue-title" tabindex="-1">{{ props.archived ? '已归档' : (states[status]?.label || '全部事件') }}</h3>
      <small>{{ items.length }}{{ hasMore ? '+' : '' }}</small>
      <button class="ghost row" aria-label="刷新队列" :disabled="pending" @click="refresh++"><Icon name="refresh" /></button>
    </div>
    <form class="row search" @submit.prevent="search">
      <input id="queue-search" v-model="text" type="search" maxlength="200" spellcheck="false"
        placeholder="搜索标题或工单 ID" aria-label="标题或工单 ID">
      <button type="submit" class="row" aria-label="搜索"><Icon name="search" /></button>
    </form>
    <p v-if="pending" role="status">正在加载工单…</p>
    <p v-else-if="error" role="alert">加载失败，请刷新重试。</p>
    <p v-else-if="!items.length" role="status">{{ query || status ? '没有符合条件的工单。' : '暂无工单。' }}
      <button v-if="query || status" type="button" @click="clearFilters">查看全部工单</button>
    </p>
    <ul v-else>
      <li v-for="item in items" :key="item.id">
        <button type="button" :data-case="item.id" :disabled="disabled" :aria-current="selectedId === item.id ? 'true' : undefined"
          @click="$emit('select', item.id)">
          <StatusMark :status="item.status" />
          <code>{{ item.id.slice(0, 8) }}</code>
          <span class="truncate" :title="item.title">{{ item.title }}</span>
          <small>{{ states[item.status]?.label || item.status }}</small>
        </button>
      </li>
    </ul>
    <nav v-if="offset || hasMore" class="pages" aria-label="工单分页">
      <button type="button" :disabled="!offset || pending" @click="offset = Math.max(0, offset - pageSize)">上一页</button>
      <span>第 {{ offset / pageSize + 1 }} 页</span>
      <button type="button" :disabled="!hasMore || nextOffsetBlocked || pending" @click="nextPage">下一页</button>
    </nav>
    <p v-if="nextOffsetBlocked" class="muted" role="status">已达分页上限，请使用搜索条件缩小范围。</p>
  </section>
</template>

<style scoped>
section { min-width: 0; container-type: inline-size; display: flex; flex-direction: column; }
.heading, form, p, nav { padding: 10px var(--gutter); }
.heading button { margin-left: auto; }
form { border-bottom: 1px solid var(--rule); }
.search input { max-width: 480px; font: var(--type-list); }
.search button { height: 34px; }
ul { list-style: none; padding: 0; overflow: auto; }
li button {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 0 var(--gutter);
  border: none;
  border-bottom: 1px solid var(--rule);
  border-radius: 0;
  font: var(--type-list);
  height: var(--row);
  text-align: left;
}
li button:focus-visible { outline-offset: -2px; }
li button[aria-current] { font: var(--type-nav); background: var(--tint); box-shadow: inset 3px 0 var(--accent); }
li svg, code, small { flex: none; }
code { width: 66px; }
li small { margin-left: auto; }
.pages { display: flex; justify-content: space-between; align-items: center; font: var(--type-caption); }
@container (max-width: 480px) {
  li button { display: grid; grid-template-columns: 14px minmax(0, 1fr) auto; gap: 0 8px; height: 60px; padding: 8px 12px; }
  .truncate { grid-column: 2 / 4; grid-row: 1; }
  code { grid-column: 2; }
}
</style>
