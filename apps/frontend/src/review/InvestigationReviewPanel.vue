<script setup>
import { computed } from 'vue'
import { reviewStatusLabels } from './reviewApi.js'

const props = defineProps({
  report: { type: Object, default: null },
  review: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

const reviewBadgeClasses = {
  PENDING: 'pf-badge--warning',
  APPROVED: 'pf-badge--success',
  CHANGES_REQUESTED: 'pf-badge--danger',
}

const isCurrentReview = computed(() => Boolean(
  props.review
  && props.report
  && props.review.runId === props.report.runId
  && props.review.reportVersion === props.report.version,
))

const reviewDisplayLabel = computed(() => {
  if (!props.review) return ''
  if (props.review.status === 'PENDING') return '待人工复核'
  return reviewStatusLabels[props.review.status] ?? props.review.status
})

const gapPairing = computed(() => {
  const gaps = props.report?.gaps ?? []
  const actions = props.report?.actions ?? []
  const gapIds = new Set(gaps.map((gap) => gap.id))
  const byGapId = new Map()
  const unmatchedActions = []

  for (const action of actions) {
    if (action.gapId && gapIds.has(action.gapId)) {
      const list = byGapId.get(action.gapId) ?? []
      list.push(action)
      byGapId.set(action.gapId, list)
    } else {
      unmatchedActions.push(action)
    }
  }

  return {
    pairedGaps: gaps.map((gap) => ({
      gap,
      actions: byGapId.get(gap.id) ?? [],
    })),
    unmatchedActions,
  }
})

function formatTime(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : formatter.format(date)
}
</script>

<template>
  <section class="review-panel" aria-label="人工复核" :aria-busy="loading">
    <div class="panel-heading">
      <h4>人工复核</h4>
      <span v-if="report && loading" class="pf-muted" role="status">更新中…</span>
    </div>

    <p v-if="!report && loading" class="pf-muted" role="status">正在加载调查报告…</p>
    <p v-else-if="!report && error" class="pf-notice pf-notice--error" role="alert">{{ error }}</p>
    <p v-else-if="!report" class="pf-muted">调查完成后可在这里查看报告并复核。</p>
    <template v-else>
      <p v-if="error" class="pf-notice pf-notice--error refresh-alert" role="alert">{{ error }}</p>

      <!-- 人工复核结果区（独立于 AI 结论区，严格校验 runId 与 reportVersion） -->
      <div v-if="review" class="review-decision" :class="{ 'review-decision--stale': !isCurrentReview }">
        <template v-if="isCurrentReview">
          <div class="review-decision-row">
            <span class="pf-badge" :class="reviewBadgeClasses[review.status] ?? 'pf-badge--neutral'">
              {{ reviewDisplayLabel }}
            </span>
            <span v-if="review.reviewedBy || review.reviewedAt" class="review-meta pf-muted">
              <span v-if="review.reviewedBy" class="pf-mono">{{ review.reviewedBy }}</span>
              <span v-if="review.reviewedBy && review.reviewedAt" aria-hidden="true">·</span>
              <time v-if="review.reviewedAt" class="pf-mono" :datetime="review.reviewedAt">{{ formatTime(review.reviewedAt) }}</time>
            </span>
          </div>
          <p v-if="review.note" class="review-note">{{ review.note }}</p>
        </template>
        <template v-else>
          <p class="pf-muted">
            <span class="pf-badge pf-badge--neutral">历史报告复核记录</span>
            <span class="stale-review-detail">
              针对运行 <code class="pf-mono">{{ review.runId.slice(0, 8) }}</code> · 报告 <span class="pf-mono">v{{ review.reportVersion }}</span>（{{ reviewStatusLabels[review.status] ?? review.status }}）
            </span>
          </p>
        </template>
      </div>

      <!-- AI 调查结论、引文与缺口补证区 -->
      <div class="ai-findings">
        <div class="ai-findings-header">
          <span class="ai-findings-tag">AI 调查报告</span>
          <span class="pf-mono pf-muted">v{{ report.version }}</span>
        </div>

        <div v-if="report.claims.length" class="finding-group">
          <h5>结论与引文</h5>
          <ul class="claims-list">
            <li v-for="(claim, index) in report.claims" :key="index" class="claim-item">
              <p class="claim-text">{{ claim.text }}</p>
              <div v-if="claim.citations?.length" class="citation-list" aria-label="关联证据引文">
                <span
                  v-for="citation in claim.citations"
                  :key="citation.evidenceId + ':' + citation.version"
                  class="citation-chip pf-mono"
                >
                  <span aria-hidden="true">{{ citation.evidenceId.slice(0, 8) }} · v{{ citation.version }}</span>
                  <span class="pf-sr-only">证据 {{ citation.evidenceId }} 版本 {{ citation.version }}</span>
                </span>
              </div>
            </li>
          </ul>
        </div>

        <div v-if="gapPairing.pairedGaps.length" class="finding-group">
          <h5>证据缺口与建议补证</h5>
          <ul class="gaps-list">
            <li v-for="entry in gapPairing.pairedGaps" :key="entry.gap.id" class="gap-item">
              <p class="gap-text">{{ entry.gap.description }}</p>
              <ul v-if="entry.actions.length" class="gap-actions">
                <li v-for="(action, idx) in entry.actions" :key="idx" class="gap-action-item">
                  <span class="gap-action-prefix">建议补证</span>
                  <span>{{ action.description }}</span>
                </li>
              </ul>
            </li>
          </ul>
        </div>

        <div v-if="gapPairing.unmatchedActions.length" class="finding-group">
          <h5>其他建议补证</h5>
          <ul class="unmatched-actions">
            <li v-for="(action, index) in gapPairing.unmatchedActions" :key="index">
              {{ action.description }}
            </li>
          </ul>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.review-panel {
  padding-top: var(--pf-space-3);
  border-top: 1px solid var(--pf-divider-subtle);
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-3);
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

h5 {
  font-size: var(--pf-text-xs);
  font-weight: 600;
  color: var(--pf-text-secondary);
}

.refresh-alert {
  padding: 0.45rem 0.7rem;
  font-size: var(--pf-text-xs);
}

.review-decision {
  display: grid;
  gap: var(--pf-space-2);
  padding: var(--pf-space-3);
  border: 1px solid var(--pf-divider-subtle);
  border-radius: var(--pf-radius-sm);
  background: var(--pf-bg-surface);
}

.review-decision--stale {
  background: var(--pf-bg-subtle);
}

.review-decision-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
}

.review-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem;
}

.review-note {
  max-width: var(--pf-measure-prose);
  color: var(--pf-text-primary);
  font-size: var(--pf-text-sm);
  line-height: var(--pf-leading-prose);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.stale-review-detail {
  margin-left: var(--pf-space-2);
  color: var(--pf-text-secondary);
  overflow-wrap: anywhere;
}

.ai-findings {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-3);
  padding-left: var(--pf-space-3);
  border-left: 2px solid var(--pf-accent);
}

.ai-findings-header {
  display: flex;
  align-items: center;
  gap: var(--pf-space-2);
}

.ai-findings-tag {
  color: var(--pf-accent);
  font-size: var(--pf-text-xs);
  font-weight: 600;
}

.finding-group {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-2);
}

.claims-list,
.gaps-list,
.gap-actions,
.unmatched-actions {
  list-style: none;
  margin: 0;
  padding: 0;
}

.claims-list,
.gaps-list {
  display: grid;
  gap: var(--pf-space-3);
}

.claim-item,
.gap-item {
  display: grid;
  gap: 0.35rem;
  min-width: 0;
}

.claim-text,
.gap-text {
  max-width: var(--pf-measure-prose);
  color: var(--pf-text-primary);
  font-size: var(--pf-text-sm);
  line-height: var(--pf-leading-prose);
  overflow-wrap: anywhere;
}

.citation-list {
  display: flex;
  flex-wrap: wrap;
  gap: 0.35rem;
}

.citation-chip {
  display: inline-flex;
  align-items: center;
  padding: 0.1rem 0.45rem;
  border: 1px solid var(--pf-divider-strong);
  border-radius: var(--pf-radius-xs);
  background: var(--pf-bg-subtle);
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
  line-height: 1.4;
}

.gap-actions {
  display: grid;
  gap: 0.35rem;
  padding-left: var(--pf-space-3);
  border-left: 2px solid var(--pf-warning-border);
}

.gap-action-item {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 0.4rem;
  max-width: var(--pf-measure-prose);
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-sm);
  line-height: var(--pf-leading-normal);
  overflow-wrap: anywhere;
}

.gap-action-prefix {
  padding: 0.05rem 0.375rem;
  border-radius: var(--pf-radius-xs);
  background: var(--pf-warning-bg);
  color: var(--pf-warning-text);
  font-size: var(--pf-text-xs);
  font-weight: 600;
  flex-shrink: 0;
}

.unmatched-actions {
  display: grid;
  gap: 0.35rem;
  padding-left: var(--pf-space-4);
  list-style: disc;
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-sm);
}

.unmatched-actions li {
  max-width: var(--pf-measure-prose);
  overflow-wrap: anywhere;
}
</style>
