<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import InvestigationReviewPanel from '../review/LegacyInvestigationReviewPanel.vue'
import {
  createInvestigationRun, investigationErrorMessage, listInvestigationRuns,
  readInvestigationRun, runErrorLabels, runStatusLabels,
} from './investigationApi.js'

const props = defineProps({
  open: { type: Boolean, required: true },
  extractions: { type: Array, required: true },
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['inspect'])
const extracting = computed(() => props.extractions.some(item => ['QUEUED', 'RUNNING'].includes(item.state)))
const unreadable = computed(() => props.extractions.filter(item => item.state === 'FAILED').length)
const readyCount = computed(() => props.extractions.filter(item => item.state === 'SUCCEEDED').length)
const pageSize = 5
const open = computed(() => props.open)
const runs = ref(null)
const latest = ref(null)
const visited = ref(false)
onMounted(() => loadPage())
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
    const read = (offset, limit) => listInvestigationRuns(props.credential, props.caseId, {
      limit, offset, signal: requests.signal,
    })
    const [page, first] = await Promise.all([read(start, pageSize), start ? read(0, 1) : null])
    if (requests.signal.aborted) return
    offset.value = start
    runs.value = page.items
    latest.value = (first ?? page).items[0] ?? null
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
      latest.value = run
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
watch([busy, refreshDue], ([loading, due]) => {
  if (loading || !due) return
  refreshDue.value = false
  if (!latest.value || latest.value.evidenceSetVersion < readyCount.value) loadPage()
})
watch(open, visible => {
  if (visible) visited.value = true
})

// The collapsed header follows the newest run, even when an older report is selected.
watch([open, latest, selected, busy, error], ([visible, newest, run, pending, message], _, onCleanup) => {
  if (pending || message) return
  const tracked = visible && run?.id !== newest?.id ? [newest, run] : [newest]
  const active = tracked.filter(item => ['QUEUED', 'RUNNING'].includes(item?.status))
  if (!active.length) return
  const poll = new AbortController()
  const timer = setTimeout(async () => {
    try {
      const updates = await Promise.all(active.map(item =>
        readInvestigationRun(props.credential, props.caseId, item.id, poll.signal)))
      if (poll.signal.aborted) return
      const update = item => updates.find(next => next.id === item.id) ?? item
      if (latest.value) latest.value = update(latest.value)
      runs.value = runs.value.map(update)
    } catch (cause) {
      if (!poll.signal.aborted) error.value = investigationErrorMessage(cause)
    }
  }, 5000)
  onCleanup(() => {
    clearTimeout(timer)
    poll.abort()
  })
})

const badgeClasses = {
  QUEUED: 'pf-badge--neutral',
  RUNNING: 'pf-badge--info',
  SUCCEEDED: 'pf-badge--success',
  FAILED: 'pf-badge--danger',
}

function formatTime(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : formatter.format(date)
}

const summary = computed(() => {
  if (extracting.value) return { state: 'queued', label: '附件识别中', badge: 'pf-badge--info' }
  const status = runs.value && latest.value?.status
  if (status) return { state: status.toLowerCase(), label: runStatusLabels[status], badge: badgeClasses[status] }
  if (error.value) return { state: 'error', label: '加载异常', badge: 'pf-badge--danger' }
  if (busy.value) return { state: 'loading', label: '更新中', badge: 'pf-badge--neutral' }
  return { state: 'empty', label: '暂无调查记录', badge: 'pf-badge--neutral' }
})
defineExpose({ summary })
</script>

<template>
  <section class="runs-panel" aria-label="调查运行" :aria-busy="busy">
    <div class="panel-heading">
      <h4>调查运行</h4>
      <div class="run-actions">
        <button type="button" :disabled="busy" @click="loadPage()">刷新</button>
        <button v-if="runs" class="pf-btn-primary" type="button" :disabled="busy || extracting" @click="startRun">
          {{ retryKey ? '重试发起' : '发起调查' }}
        </button>
      </div>
    </div>
    <p v-if="extracting" class="pf-muted" role="status">文字提取完成后，有新增可读证据时将自动调查。</p>
    <p v-if="unreadable" class="pf-field-error" role="alert">{{ unreadable }} 份附件无法识别，未纳入自动调查，请核对原件。</p>
    <p v-if="error" class="pf-notice pf-notice--error refresh-alert" role="alert">{{ error }}</p>
    <p v-if="busy" class="pf-muted" role="status">正在处理调查请求…</p>
    <template v-if="runs">
      <p v-if="!runs.length && !extracting && !busy" class="pf-muted">暂无调查记录，可根据当前证据发起调查。</p>
      <ul v-if="runs.length" class="runs-list">
        <li v-for="(run, index) in runs" :key="run.id" class="run-item">
          <button type="button" class="run-row" :aria-pressed="selectedId === run.id"
            :disabled="busy" @click="selectedId = run.id">
            <span class="pf-badge" :class="badgeClasses[run.status] ?? 'pf-badge--neutral'">
              <span
                v-if="run.status === 'QUEUED' || run.status === 'RUNNING'"
                class="run-dot"
                :class="{
                  'run-dot--queued': run.status === 'QUEUED',
                  'run-dot--running': run.status === 'RUNNING',
                  'run-dot--active': !offset && index === 0 && run.status === 'RUNNING',
                }"
                aria-hidden="true"
              ></span>
              <span>{{ runStatusLabels[run.status] ?? run.status }}</span>
            </span>
            <span class="run-meta pf-muted">
              <time class="pf-mono" :datetime="run.createdAt">{{ formatTime(run.createdAt) }}</time>
              <template v-if="run.evidenceSetVersion !== undefined">
                <span aria-hidden="true">·</span>
                <span class="pf-mono">证据集 v{{ run.evidenceSetVersion }}</span>
              </template>
            </span>
          </button>
          <p v-if="run.errorCode" class="run-error pf-field-error">
            调查运行失败：{{ runErrorLabels[run.errorCode] ?? run.errorCode }}
          </p>
        </li>
      </ul>
    </template>
    <div v-if="runs && (offset || hasMore)" class="pages">
      <button type="button" :disabled="busy || !offset" @click="loadPage(offset - pageSize)">上一页</button>
      <span>第 {{ offset / pageSize + 1 }} 页</span>
      <button type="button" :disabled="busy || !hasMore || offset + pageSize > 1_000_000"
        @click="loadPage(offset + pageSize)">下一页</button>
    </div>
    <p v-if="selected && readyCount > selected.evidenceSetVersion" class="pf-muted" role="status">
      当前调查未包含最新附件，请查看第一页最新调查。
    </p>
    <p v-if="selected && latest && selected.id !== latest.id" class="pf-notice pf-notice--warning">
      正在查看历史调查，复核仅针对所选报告。
    </p>
    <InvestigationReviewPanel v-if="visited && selected?.status === 'SUCCEEDED'" :key="selected.id"
      :case-id="caseId" :run-id="selected.id" :credential="credential" @inspect="emit('inspect', $event)" />
    <p v-else-if="['QUEUED', 'RUNNING'].includes(selected?.status) && !error" class="pf-muted" role="status">正在等待调查结果，状态将自动更新。</p>
  </section>
</template>

<style scoped>
.runs-panel {
  grid-template-columns: minmax(0, 1fr);
  display: grid;
  gap: var(--pf-space-2);
}

.run-actions, .pages { display: flex; flex-wrap: wrap; align-items: center; gap: var(--pf-space-2); }
.pages { justify-content: flex-end; font-size: var(--pf-text-sm); }
.run-row[aria-pressed="true"] { border-color: var(--pf-accent); background: var(--pf-bg-subtle); }

.panel-heading {
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
}

h4 {
  font-size: var(--pf-text-sm);
  font-weight: 600;
  color: var(--pf-text-primary);
}

.refresh-alert {
  padding: 0.45rem 0.7rem;
  font-size: var(--pf-text-xs);
}

.runs-list {
  list-style: none;
  margin: 0;
  padding: 0;
  border-top: 1px solid var(--pf-divider-subtle);
}

.run-item {
  display: grid;
  gap: var(--pf-space-1);
  padding: var(--pf-space-2) 0;
  border-bottom: 1px solid var(--pf-divider-subtle);
}

.run-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
}

.run-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem;
}

.run-dot {
  width: 0.45rem;
  height: 0.45rem;
  border-radius: var(--pf-radius-pill);
  flex-shrink: 0;
}

.run-dot--queued {
  background: var(--pf-control-border);
}

.run-dot--running {
  background: linear-gradient(135deg, var(--pf-ai-prism-1), var(--pf-ai-prism-2), var(--pf-ai-prism-3));
}

.run-dot--active {
  animation: pf-ai-pulse 2.4s ease-in-out infinite;
}

.run-error {
  overflow-wrap: anywhere;
}
</style>
