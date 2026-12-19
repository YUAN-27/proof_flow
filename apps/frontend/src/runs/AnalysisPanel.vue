<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import ReviewForm from '../review/ReviewForm.vue'
import { RegistryPanel, validRunsFor } from '../ui/registry.js'
import {
  createInvestigationRun, investigationErrorMessage, listInvestigationRuns,
  readInvestigationRun, runStatusLabels,
} from './investigationApi.js'
import { creationAttemptFailure, nextAttemptKey } from './idempotency.js'

const props = defineProps({
  open: { type: Boolean, required: true },
  extractions: { type: Array, required: true },
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['inspect', 'supplement'])
const extracting = computed(() => props.extractions.some(item => ['QUEUED', 'RUNNING'].includes(item.state)))
const unreadable = computed(() => props.extractions.filter(item => item.state === 'FAILED').length)
const readyCount = computed(() => props.extractions.filter(item => item.state === 'SUCCEEDED').length)
const pageSize = 5
const open = computed(() => props.open)
const runs = ref(null)
const latest = ref(null)
const visited = ref(props.open)
onMounted(() => loadPage())
const offset = ref(0)
const hasMore = ref(false)
const selectedId = ref(null)
// CaseWorkspace remounts this panel when leaving the case.
const drafts = ref(new Map())
function saveDraft(id, draft) {
  if (draft) drafts.value.set(id, draft)
  else drafts.value.delete(id)
}
const selected = computed(() => runs.value?.find(run => run.id === selectedId.value))
const busy = ref(false)
const error = ref('')
const retryKey = ref(null)
const requests = new AbortController()
onUnmounted(() => requests.abort())

function checkRuns(items) {
  if (!validRunsFor(props.caseId, items)) throw new Error('Invalid investigation run')
}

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
    checkRuns(page.items)
    if (first) checkRuns(first.items)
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
    if ([401, 403, 404].includes(cause.status)) drafts.value.clear()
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
    retryKey.value = nextAttemptKey(retryKey.value)
    const run = await createInvestigationRun(props.credential, props.caseId, retryKey.value, requests.signal)
    if (requests.signal.aborted) return
    checkRuns([run])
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
    const failure = creationAttemptFailure(cause)
    if (!failure.retainKey) retryKey.value = null
    error.value = failure.message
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
  // Snapshot versions are server-assigned, not the number of successful OCR jobs.
  loadPage()
})
watch(open, visible => {
  if (visible) visited.value = true
})

// Keep the newest run current when viewing an older report.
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
      checkRuns(updates)
      if (updates.some((item, index) => item.id !== active[index].id)) throw new Error('Unexpected run')
      const update = item => updates.find(next => next.id === item.id) ?? item
      if (latest.value) latest.value = update(latest.value)
      runs.value = runs.value.map(update)
    } catch (cause) {
      if (!poll.signal.aborted) error.value = investigationErrorMessage(cause)
    }
  }, visible ? 2000 : 5000)
  onCleanup(() => {
    clearTimeout(timer)
    poll.abort()
  })
})
const summary = computed(() => {
  if (extracting.value) return '附件识别中'
  if (error.value) return '加载异常'
  if (latest.value) return runStatusLabels[latest.value.status]
  return busy.value ? '更新中' : '暂无调查'
})
async function showLatest() {
  if (busy.value) return
  if (offset.value || error.value) await loadPage(0)
  if (!error.value && latest.value) selectedId.value = latest.value.id
}
defineExpose({ summary, latest, busy, showLatest })
</script>

<template>
  <section class="runs-panel" aria-label="调查运行" :aria-busy="busy">
    <div class="row">
      <h4>调查运行</h4>
      <div class="row">
        <button type="button" :disabled="busy" @click="loadPage()">刷新</button>
        <button v-if="runs && !credential.demo" class="primary" type="button" :disabled="busy || extracting" @click="startRun">
          {{ retryKey ? '重试发起' : '发起调查' }}
        </button>
      </div>
    </div>
    <p v-if="extracting" class="muted" role="status">文字提取完成后，有新增可读证据时将自动调查。</p>
    <p v-if="unreadable" class="failure" role="alert">{{ unreadable }} 份附件无法识别，未纳入自动调查，请核对原件。</p>
    <p v-if="error" class="failure" role="alert">{{ error }}</p>
    <p v-if="busy" class="muted" role="status">正在处理调查请求…</p>
    <template v-if="runs">
      <p v-if="!runs.length && !extracting && !busy" class="muted">暂无调查记录，可根据当前证据发起调查。</p>
      <RegistryPanel v-if="runs.length" kind="runs" :data="{ runs }" :loading="busy"
        :selected-id="selectedId" @select="selectedId = $event" />
    </template>
    <div v-if="runs && (offset || hasMore)" class="pages">
      <button type="button" :disabled="busy || !offset" @click="loadPage(offset - pageSize)">上一页</button>
      <span>第 {{ offset / pageSize + 1 }} 页</span>
      <button type="button" :disabled="busy || !hasMore || offset + pageSize > 1_000_000"
        @click="loadPage(offset + pageSize)">下一页</button>
    </div>
    <p v-if="selected && latest && latest.evidenceSetVersion > selected.evidenceSetVersion" class="muted" role="status">
      当前调查未包含最新附件。
    </p>
    <p v-if="selected && latest && selected.id !== latest.id" class="muted">
      正在查看历史调查，复核仅针对所选报告。
      <button type="button" :disabled="busy" @click="showLatest">查看最新调查</button>
    </p>
    <ReviewForm v-if="visited && selected?.status === 'SUCCEEDED'" :key="selected.id"
      :draft="drafts.get(selected.id)" @draft="saveDraft"
      :case-id="caseId" :run-id="selected.id" :credential="credential" @inspect="emit('inspect', $event)">
      <template #supplement="{ note }">
        <div class="follow-up row">
          <span>补充附件后，系统会根据新增的可读证据重新调查。原复核记录将保留。</span>
          <button type="button" :disabled="busy || !!error || !latest"
            @click="emit('supplement', { note, runId: selected.id, snapshot: latest.evidenceSetVersion })">
            去补充证据
          </button>
        </div>
      </template>
    </ReviewForm>
    <RegistryPanel v-else-if="selected?.progress && !error" :key="selected.id" kind="progress"
      :data="{ progress: selected.progress }" @inspect="emit('inspect', $event)" />
    <p v-else-if="['QUEUED', 'RUNNING'].includes(selected?.status) && !error" class="muted" role="status">正在等待调查结果，状态将自动更新。</p>
  </section>
</template>

<style scoped>
.follow-up { padding: 12px; background: var(--tint); font: var(--type-list); }
.row, .pages { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
section > .row, .pages { justify-content: space-between; }
p, .pages { margin-top: 8px; font: var(--type-list); }
</style>
