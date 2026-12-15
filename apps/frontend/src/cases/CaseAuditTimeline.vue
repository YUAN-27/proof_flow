<script setup>
import { ref, watch } from 'vue'
import { readCaseAudit } from './caseApi.js'

const props = defineProps({
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
  states: { type: Object, required: true },
  version: { type: Number, required: true },
})
const entries = ref(null)
const error = ref(false)
const retry = ref(0)
const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

watch([() => props.caseId, () => props.version, () => props.credential, retry], async (_, __, onCleanup) => {
  const request = new AbortController()
  onCleanup(() => request.abort())
  error.value = false
  entries.value = null
  try {
    const history = await readCaseAudit(props.credential, props.caseId, request.signal)
    if (!request.signal.aborted) entries.value = history
  } catch {
    if (!request.signal.aborted) error.value = true
  }
}, { immediate: true })

function action(entry) {
  const label = props.states[entry.status]?.label ?? entry.status
  if (entry.operation === 'CREATED') return '创建工单'
  return `${props.states[entry.previousStatus]?.label ?? entry.previousStatus} → ${label}`
}
</script>

<template>
  <section class="timeline workspace-type" aria-labelledby="timeline-title">
    <h4 id="timeline-title">处理历史</h4>
    <div v-if="error">
      <p role="alert">处理历史暂不可用。</p>
      <button type="button" @click="retry++">重试</button>
    </div>
    <p v-else-if="!entries" role="status">正在加载处理历史…</p>
    <p v-else-if="!entries.length">暂无处理记录。</p>
    <ol v-else>
      <li v-for="entry in entries" :key="entry.version">
        <strong>{{ action(entry) }}</strong> <small>v{{ entry.version }}</small>
        <span>{{ entry.actorId }} · <time :datetime="entry.occurredAt">{{ formatter.format(new Date(entry.occurredAt)) }}</time></span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
ol { list-style: none; padding: 0; margin-top: 16px; }
li { font: var(--type-list); padding: 0 0 20px 20px; position: relative; }
li::before { content: ""; position: absolute; left: 0; top: 6px; width: 8px; height: 8px; border: 1px solid var(--accent); border-radius: 50%; }
li:not(:last-child)::after { content: ""; position: absolute; left: 4px; top: 16px; bottom: -6px; border-left: 1px solid var(--rule); }
span { display: block; color: var(--text-secondary); font: var(--type-caption); }
</style>
