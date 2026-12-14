<script setup>
import { ref, watch } from 'vue'
import { readCaseAudit } from './caseApi.js'

const props = defineProps({
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
  states: { type: Object, required: true },
  version: { type: Number, required: true },
})
const emit = defineEmits(['count-change'])

const entries = ref(null)
const error = ref(false)
const retry = ref(0)
const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

watch([() => props.caseId, () => props.version, () => props.credential, retry], async (_, __, onCleanup) => {
  const request = new AbortController()
  onCleanup(() => request.abort())
  error.value = false
  entries.value = null
  emit('count-change', null)
  try {
    const history = await readCaseAudit(props.credential, props.caseId, request.signal)
    if (!request.signal.aborted) {
      entries.value = history
      emit('count-change', history.length)
    }
  } catch {
    if (!request.signal.aborted) {
      error.value = true
      emit('count-change', null)
    }
  }
}, { immediate: true })

function action(entry) {
  const label = props.states[entry.status]?.label ?? entry.status
  if (entry.operation === 'CREATED') return '创建工单'
  return `${props.states[entry.previousStatus]?.label ?? entry.previousStatus} → ${label}`
}
</script>

<template>
  <section class="timeline" aria-label="处理历史记录">
    <div v-if="error" class="timeline-error">
      <p class="pf-field-error" role="alert">处理历史暂不可用。</p>
      <button type="button" class="retry-btn" @click="retry++">重试</button>
    </div>
    <p v-else-if="!entries" class="pf-muted" role="status">正在加载处理历史…</p>
    <p v-else-if="!entries.length" class="pf-muted">暂无处理记录。</p>
    <ol v-else class="timeline-list">
      <li v-for="entry in entries" :key="entry.version">
        <strong class="timeline-action">{{ action(entry) }}</strong>
        <span class="timeline-meta">
          <span class="pf-mono">{{ entry.actorId }}</span>
          <span aria-hidden="true">·</span>
          <time class="pf-mono" :datetime="entry.occurredAt">{{ formatter.format(new Date(entry.occurredAt)) }}</time>
        </span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.timeline {
  padding-top: var(--pf-space-3);
}

.timeline-error {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-3);
}

.retry-btn {
  min-height: 1.875rem;
  padding: 0.25rem 0.7rem;
  font-size: var(--pf-text-xs);
}

.timeline-list {
  list-style: none;
  margin: 0;
  padding: 0 0 0 var(--pf-space-4);
  border-left: 2px solid var(--pf-divider-strong);
  display: grid;
  gap: var(--pf-space-3);
}

.timeline-list li {
  position: relative;
  display: grid;
  gap: 0.15rem;
  min-width: 0;
  overflow-wrap: anywhere;
}

.timeline-list li::before {
  content: '';
  position: absolute;
  left: calc(-1 * var(--pf-space-4) - 0.3125rem);
  top: 0.42rem;
  width: 0.5rem;
  height: 0.5rem;
  border-radius: var(--pf-radius-pill);
  background: var(--pf-control-border);
  box-shadow: 0 0 0 2px var(--pf-bg-surface);
}

.timeline-action {
  color: var(--pf-text-primary);
  font-size: var(--pf-text-sm);
  font-weight: 600;
}

.timeline-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem;
  color: var(--pf-text-muted);
  font-size: var(--pf-text-xs);
}
</style>
