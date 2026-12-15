<script setup>
import StatusMark from '../ui/StatusMark.vue'
import { runErrorLabels, runStatusLabels } from './investigationApi.js'

defineEmits(['select'])
defineProps({
  selectedId: { type: String, default: null },
  runs: { type: Array, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })
</script>

<template>
  <section class="runs-panel" aria-label="调查运行" :aria-busy="loading">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading && !runs" role="status">正在加载调查运行…</p>
    <p v-else-if="!runs">调查运行接口待接入。</p>
    <p v-else-if="!runs.length">暂无调查记录。</p>
    <ul v-else>
      <li v-for="run in runs" :key="run.id">
        <button type="button" class="row ghost" :aria-pressed="selectedId === run.id"
          :disabled="loading" @click="$emit('select', run.id)">
          <StatusMark :status="run.status" />
          <code>{{ run.id.slice(0, 8) }}</code>
          <strong>{{ runStatusLabels[run.status] ?? run.status }}</strong>
          <small>证据集 v{{ run.evidenceSetVersion }}</small>
        </button>
        <time :datetime="run.createdAt">{{ formatter.format(new Date(run.createdAt)) }}</time>
        <p v-if="run.errorCode">{{ runErrorLabels[run.errorCode] ?? run.errorCode }}</p>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.runs-panel { margin-top: 8px; }
h4, p { margin: 0; }
p { color: var(--text-secondary); }
ul { max-height: 160px; overflow: auto; list-style: none; padding: 0; margin-top: 8px; }
li { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 8px 0; border-bottom: 1px solid var(--rule); }
li p { flex-basis: 100%; }
button { flex-wrap: wrap; font: var(--type-list); }
button[aria-pressed=true] { background: var(--tint); }
time { margin-left: auto; }
</style>
