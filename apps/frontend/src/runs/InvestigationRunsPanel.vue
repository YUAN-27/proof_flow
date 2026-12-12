<script setup>
import { runErrorLabels, runStatusLabels } from './investigationApi.js'

defineProps({
  runs: { type: Array, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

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
</script>

<template>
  <section class="runs-panel" aria-label="调查运行" :aria-busy="loading">
    <div class="panel-heading">
      <h4>调查运行</h4>
      <span v-if="runs !== null && loading" class="pf-muted" role="status">更新中…</span>
    </div>

    <p v-if="runs === null && loading" class="pf-muted" role="status">正在加载调查运行…</p>
    <p v-else-if="runs === null && error" class="pf-notice pf-notice--error" role="alert">{{ error }}</p>
    <p v-else-if="runs === null" class="pf-muted">调查运行接口待接入。</p>
    <template v-else>
      <p v-if="error" class="pf-notice pf-notice--error refresh-alert" role="alert">{{ error }}</p>
      <p v-if="!runs.length" class="pf-muted">暂无调查记录。</p>
      <ul v-else class="runs-list">
        <li v-for="(run, index) in runs" :key="run.id" class="run-item">
          <div class="run-row">
            <span class="pf-badge" :class="badgeClasses[run.status] ?? 'pf-badge--neutral'">
              <span
                v-if="run.status === 'QUEUED' || run.status === 'RUNNING'"
                class="run-dot"
                :class="{
                  'run-dot--queued': run.status === 'QUEUED',
                  'run-dot--running': run.status === 'RUNNING',
                  'run-dot--active': index === 0 && run.status === 'RUNNING',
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
          </div>
          <p v-if="run.errorCode" class="run-error pf-field-error" role="alert">
            调查运行失败：{{ runErrorLabels[run.errorCode] ?? run.errorCode }}
          </p>
        </li>
      </ul>
    </template>
  </section>
</template>

<style scoped>
.runs-panel {
  padding-top: var(--pf-space-3);
  display: grid;
  gap: var(--pf-space-2);
}

.panel-heading {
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
