<script setup>
import { runErrorLabels, runStatusLabels } from './investigationApi.js'

defineProps({
  runs: { type: Array, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })
</script>

<template>
  <section class="runs-panel" aria-label="调查运行" :aria-busy="loading">
    <h4>调查运行</h4>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">正在加载调查运行…</p>
    <p v-else-if="!runs">调查运行接口待接入。</p>
    <p v-else-if="!runs.length">暂无调查记录。</p>
    <ul v-else>
      <li v-for="run in runs" :key="run.id">
        <strong>{{ runStatusLabels[run.status] ?? run.status }}</strong>
        <time :datetime="run.createdAt">{{ formatter.format(new Date(run.createdAt)) }}</time>
        <p v-if="run.errorCode">{{ runErrorLabels[run.errorCode] ?? run.errorCode }}</p>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.runs-panel { margin-top: 1rem; }
h4, p { margin: 0; }
p, time { color: #536278; font-size: .875rem; }
ul { margin: .5rem 0 0; padding-left: 1.25rem; }
li { margin-bottom: .35rem; }
time { margin-left: .65rem; }
</style>
