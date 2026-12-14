<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import InvestigationReviewPanel from '../review/InvestigationReviewPanel.vue'
import {
  createInvestigationRun, investigationErrorMessage, listInvestigationRuns,
  readInvestigationRun, runErrorLabels, runStatusLabels,
} from './investigationApi.js'

const props = defineProps({
  extractions: { type: Array, required: true },
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['inspect'])
const extracting = computed(() => props.extractions.some(item => ['QUEUED', 'RUNNING'].includes(item.state)))
const unreadable = computed(() => props.extractions.filter(item => item.state === 'FAILED').length)
const readyCount = computed(() => props.extractions.filter(item => item.state === 'SUCCEEDED').length)
const pageSize = 5
const open = ref(false)
const runs = ref(null)
const offset = ref(0)
const hasMore = ref(false)
const selectedId = ref(null)
const selected = computed(() => runs.value?.find(run => run.id === selectedId.value))
const busy = ref(false)
const error = ref('')
const retryKey = ref(null)
const requests = new AbortController()
onUnmounted(() => requests.abort())

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

async function loadPage(start = offset.value) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const page = await listInvestigationRuns(props.credential, props.caseId, {
      limit: pageSize, offset: start, signal: requests.signal,
    })
    if (requests.signal.aborted) return
    offset.value = start
    runs.value = page.items
    hasMore.value = page.hasMore
    if (!selected.value) selectedId.value = page.items[0]?.id ?? null
  } catch (cause) {
    if (requests.signal.aborted) return
    if ((cause.status === 404 && !cause.code) || cause.status === 405) {
      runs.value = null
      error.value = '当前服务未启用调查接口，仍可查看工单和附件。'
    } else {
      if ([401, 403, 404].includes(cause.status)) runs.value = null
      error.value = investigationErrorMessage(cause)
    }
  } finally {
    busy.value = false
  }
}

async function startRun() {
  if (busy.value || extracting.value || !runs.value) return
  if (!crypto.randomUUID) {
    error.value = '请通过 HTTPS 或 localhost 打开工作台后发起调查。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    // A lost response does not tell us whether the server queued the run.
    retryKey.value ??= crypto.randomUUID()
    const run = await createInvestigationRun(props.credential, props.caseId, retryKey.value, requests.signal)
    if (requests.signal.aborted) return
    retryKey.value = null
    selectedId.value = run.id
    const others = runs.value.filter(item => item.id !== run.id)
    if (!offset.value) {
      hasMore.value ||= others.length >= pageSize
      runs.value = [run, ...others].slice(0, pageSize)
    }
  } catch (cause) {
    if (requests.signal.aborted) return
    if (cause.status >= 400 && cause.status < 500) retryKey.value = null
    error.value = retryKey.value ? '未能确认创建结果。重试会沿用本次请求，避免重复创建。' : investigationErrorMessage(cause)
    return
  } finally {
    busy.value = false
  }
  if (offset.value) await loadPage(0)
}

// Coalesce OCR completion with a page load already in flight. Keep the selected review draft.
const refreshDue = ref(false)
watch([readyCount, extracting], ([count, active], [previous, wasActive]) => {
  if (!active && (wasActive || count > previous)) refreshDue.value = true
})
watch([open, busy, refreshDue], ([visible, loading, due]) => {
  if (!visible || loading || !due) return
  refreshDue.value = false
  if (!offset.value) loadPage(0)
})
watch(open, visible => {
  if (visible && !runs.value && !busy.value) loadPage()
})

watch([open, selected, busy, error], ([visible, run, pending, message], _, onCleanup) => {
  if (!visible || pending || message || !['QUEUED', 'RUNNING'].includes(run?.status)) return
  const poll = new AbortController()
  const timer = setTimeout(async () => {
    try {
      const latest = await readInvestigationRun(props.credential, props.caseId, run.id, poll.signal)
      if (!poll.signal.aborted) runs.value = runs.value.map(item => item.id === run.id ? latest : item)
    } catch (cause) {
      if (!poll.signal.aborted) error.value = investigationErrorMessage(cause)
    }
  }, 5000)
  onCleanup(() => {
    clearTimeout(timer)
    poll.abort()
  })
})
</script>

<template>
  <details @toggle="open = $event.currentTarget.open">
    <summary>调查与复核<span v-if="extracting"> · 等待附件识别</span></summary>
    <p v-if="extracting" role="status">正在提取文字，处理结束且有新增可读证据时将自动调查。</p>
    <p v-if="unreadable" role="alert">{{ unreadable }} 份附件无法识别，未纳入自动调查，请核对原件。</p>
    <div class="toolbar" :aria-busy="busy">
      <h4>调查记录</h4>
      <button type="button" :disabled="busy" @click="loadPage()">刷新</button>
      <button v-if="runs" class="primary" type="button" :disabled="busy || extracting" @click="startRun">
        {{ retryKey ? '重试发起' : '发起调查' }}
      </button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="busy" role="status">正在处理调查请求…</p>
    <p v-else-if="!extracting && runs && !runs.length">暂无调查记录，可根据当前证据发起调查。</p>
    <ul v-if="runs?.length">
      <li v-for="run in runs" :key="run.id">
        <button type="button" :aria-pressed="selectedId === run.id" :disabled="busy" @click="selectedId = run.id">
          <strong>{{ runStatusLabels[run.status] ?? run.status }}</strong>
          <span>证据集 v{{ run.evidenceSetVersion }}</span>
          <time :datetime="run.createdAt">{{ formatter.format(new Date(run.createdAt)) }}</time>
        </button>
        <p v-if="run.errorCode">{{ runErrorLabels[run.errorCode] ?? run.errorCode }}</p>
      </li>
    </ul>
    <div v-if="runs && (offset || hasMore)" class="pages">
      <button type="button" :disabled="busy || !offset" @click="loadPage(offset - pageSize)">上一页</button>
      <span>第 {{ offset / pageSize + 1 }} 页</span>
      <button type="button" :disabled="busy || !hasMore || offset + pageSize > 1_000_000"
        @click="loadPage(offset + pageSize)">下一页</button>
    </div>
    <p v-if="selected && readyCount > selected.evidenceSetVersion" role="status">
      当前调查未包含最新附件，请查看第一页最新调查。
    </p>
    <InvestigationReviewPanel v-if="selected?.status === 'SUCCEEDED'" :key="selected.id"
      :case-id="caseId" :run-id="selected.id" :credential="credential" @inspect="emit('inspect', $event)" />
    <p v-else-if="selected && selected.status !== 'FAILED' && !error" role="status">正在等待调查结果，状态将自动更新。</p>
  </details>
</template>

<style scoped>
details { margin-top: 1.35rem; padding-top: 1rem; border-top: 1px solid #dbe3ed; }
summary { cursor: pointer; font-weight: 600; }
.toolbar, .pages, li button { display: flex; flex-wrap: wrap; align-items: center; gap: .55rem; }
.toolbar { margin: 1rem 0 .65rem; }
.toolbar h4 { margin-right: auto; }
.primary { background: #174782; border-color: #174782; color: #fff; }
.pages { justify-content: flex-end; font-size: .875rem; }
h4, p { margin: 0; }
p, time { color: #536278; font-size: .875rem; }
ul { margin: .5rem 0; padding: 0; list-style: none; }
li button { width: 100%; margin-bottom: .35rem; font-size: .875rem; border-color: #dbe3ed; }
li button[aria-pressed="true"] { border-color: #315f9d; background: #edf5ff; color: #173e70; }
time { margin-left: auto; }
[role="alert"], li p { color: #852c23; }
</style>
