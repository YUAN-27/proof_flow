<script setup>
import { computed } from 'vue'
import { runStatusLabels } from '../runs/investigationApi.js'

const props = defineProps({
  source: { type: Object, required: true },
  extractions: { type: Array, required: true },
  latest: { type: Object, default: null },
  busy: Boolean,
})
defineEmits(['open', 'dismiss'])

const states = computed(() => new Map(props.extractions.map(item => [item.evidenceId, item.state])))
const pending = computed(() => props.extractions.some(item => ['RUNNING', 'QUEUED'].includes(item.state)))
const missing = computed(() => props.source.ids.some(id => !states.value.has(id)))
const readable = computed(() => props.source.ids.filter(id => states.value.get(id) === 'SUCCEEDED').length)
const newer = computed(() => props.latest?.evidenceSetVersion > props.source.snapshot)
const progress = computed(() => {
  const { ids } = props.source
  if (!ids.length) return '请选择并上传补充附件。'
  if (missing.value) return '正在确认识别进度。若长时间未更新，请刷新附件。'
  if (pending.value) return '附件识别中，请稍候。'
  if (!readable.value) return '补充附件均未识别成功，请换用清晰的原件。'
  const result = readable.value + ' 份可读' + (readable.value < ids.length ? '，其余附件未纳入调查' : '')
  if (props.busy) return result + '。正在更新调查列表。'
  if (!newer.value) return result + '。请在 AI 分析中刷新调查列表。'
  return result + '。最新证据集 v' + props.latest.evidenceSetVersion + ' · ' + runStatusLabels[props.latest.status]
})
</script>

<template>
  <aside aria-label="补证进度">
    <strong>补充证据 · 调查 <code>{{ source.runId.slice(0, 8) }}</code></strong>
    <p v-if="source.note">复核意见：{{ source.note }}</p>
    <p role="status">{{ progress }}</p>
    <div class="row">
      <button v-if="!missing && !pending && readable && newer" type="button" :disabled="busy" @click="$emit('open')">打开最新调查</button>
      <button type="button" class="ghost" @click="$emit('dismiss')">收起补证提示</button>
    </div>
  </aside>
</template>

<style scoped>
aside { padding: 12px; background: var(--tint); border-radius: var(--radius); font: var(--type-list); }
p { margin: 4px 0; white-space: pre-line; }
.row { flex-wrap: wrap; gap: 8px; }
</style>
