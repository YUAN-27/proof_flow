<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { investigationErrorMessage, readInvestigationReport } from '../runs/investigationApi.js'
import { readInvestigationReview, reviewStatusLabels, submitInvestigationReview } from './reviewApi.js'

const props = defineProps({
  caseId: { type: String, required: true },
  runId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['inspect'])
const report = ref(null)
const review = ref(null)
const decision = ref('')
const note = ref('')
const noteLength = computed(() => Array.from(note.value.trim()).length)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const busy = computed(() => loading.value || saving.value)
const canSubmit = computed(() => review.value?.status === 'PENDING' && decision.value &&
  !busy.value && !error.value && noteLength.value <= 2000)

const requests = new AbortController()
const { signal } = requests
onUnmounted(() => requests.abort())
onMounted(refresh)

function matchesReport(document, record) {
  return document.runId === props.runId && record.runId === props.runId &&
    document.version === record.reportVersion &&
    Number.isSafeInteger(document.version) && Number.isSafeInteger(record.version)
}

async function refresh() {
  if (busy.value) return
  loading.value = true
  error.value = ''
  try {
    const args = [props.credential, props.caseId, props.runId, signal]
    const [document, record] = await Promise.all([
      readInvestigationReport(...args), readInvestigationReview(...args),
    ])
    if (signal.aborted) return
    if (!matchesReport(document, record)) {
      error.value = '报告与复核版本不一致，请重新加载。'
      report.value = review.value = null
      return
    }
    if (report.value?.version !== document.version || review.value?.version !== record.version) {
      decision.value = ''
      note.value = ''
    }
    report.value = document
    review.value = record
  } catch (cause) {
    if (signal.aborted) return
    report.value = review.value = null
    error.value = investigationErrorMessage(cause)
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!canSubmit.value) return
  const submission = {
    reportVersion: report.value.version,
    expectedVersion: review.value.version,
    decision: decision.value,
    ...(note.value.trim() && { note: note.value.trim() }),
  }
  saving.value = true
  try {
    const result = await submitInvestigationReview(props.credential, props.caseId, props.runId, submission, signal)
    if (signal.aborted) return
    if (!matchesReport(report.value, result) || result.status !== submission.decision) {
      error.value = '复核结果与提交内容不符，请重新加载。'
      return
    }
    review.value = result
  } catch (cause) {
    if (signal.aborted) return
    // Never resubmit a decision after a conflict or an uncertain write without a fresh read.
    if ([401, 403, 404].includes(cause.status)) report.value = review.value = null
    error.value = cause.status ? investigationErrorMessage(cause) : '未能确认复核结果，请重新加载后核对。'
  } finally {
    saving.value = false
  }
}

const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })

const reviewBadgeClasses = {
  PENDING: 'pf-badge--warning',
  APPROVED: 'pf-badge--success',
  CHANGES_REQUESTED: 'pf-badge--danger',
}

const isCurrentReview = computed(() => Boolean(
  review.value
  && report.value
  && review.value.runId === report.value.runId
  && review.value.reportVersion === report.value.version,
))

const reviewDisplayLabel = computed(() => {
  if (!review.value) return ''
  if (review.value.status === 'PENDING') return '待人工复核'
  return reviewStatusLabels[review.value.status] ?? review.value.status
})

const gapPairing = computed(() => {
  const gaps = report.value?.gaps ?? []
  const actions = report.value?.actions ?? []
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
  <section class="review-panel" aria-label="人工复核" :aria-busy="busy">
    <div class="panel-heading">
      <h4>人工复核</h4>
      <button type="button" :disabled="busy" @click="refresh">重新加载</button>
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

        <p v-if="!report.claims.length" class="pf-muted">这份报告没有可引用的结论。</p>
        <div v-if="report.claims.length" class="finding-group">
          <h5>结论与引文</h5>
          <p class="pf-muted">识别文字可能有误，请点击引文核对原件。PDF 将直接下载。</p>
          <ul class="claims-list">
            <li v-for="(claim, index) in report.claims" :key="index" class="claim-item">
              <p class="claim-text">{{ claim.text }}</p>
              <div v-if="claim.citations?.length" class="citation-list" aria-label="关联证据引文">
                <button type="button"
                  v-for="citation in claim.citations"
                  :key="citation.evidenceId + ':' + citation.version"
                  class="citation-chip pf-mono"
                  :title="citation.evidenceId"
                  @click="emit('inspect', citation.evidenceId)"
                >
                  <span aria-hidden="true">{{ citation.evidenceId.slice(0, 8) }} · v{{ citation.version }}</span>
                  <span class="pf-sr-only">核对原件 {{ citation.evidenceId }} 版本 {{ citation.version }}</span>
                </button>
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
      <form v-if="review.status === 'PENDING'" @submit.prevent="submit">
        <fieldset :disabled="busy || !!error">
          <legend>复核决定</legend>
          <label v-for="choice in ['APPROVED', 'CHANGES_REQUESTED']" :key="choice">
            <input v-model="decision" type="radio" name="decision" :value="choice" required>
            {{ choice === 'APPROVED' ? '通过' : '需补充' }}
          </label>
          <label class="note">
            复核意见（选填）
            <textarea v-model="note" rows="3" :aria-invalid="noteLength > 2000" />
          </label>
          <div class="submit-row">
            <span :class="{ 'pf-field-error': noteLength > 2000 }">{{ noteLength }} / 2000 字</span>
            <button class="pf-btn-primary" type="submit" :disabled="!canSubmit">
              {{ saving ? '提交中…' : '提交复核' }}
            </button>
          </div>
        </fieldset>
      </form>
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

fieldset { margin: 0; padding: 0; border: 0; min-width: 0; font-size: var(--pf-text-sm); }
legend { padding: 0 0 var(--pf-space-2); font-weight: 600; }
label { display: inline-flex; align-items: center; gap: var(--pf-space-1); margin-right: var(--pf-space-3); }
input[type="radio"] { width: 1rem; height: 1rem; accent-color: var(--pf-accent); }
.note { display: grid; margin: var(--pf-space-3) 0; }
.submit-row, .panel-heading {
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
