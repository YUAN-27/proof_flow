<script setup>
import { computed } from 'vue'
import { reviewStatusLabels } from './reviewApi.js'
import InvestigationTrace from './InvestigationTrace.vue'

defineEmits(['inspect', 'cite'])
const props = defineProps({
  report: { type: Object, default: null },
  review: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})

const actionsByGap = computed(() => {
  const groups = new Map()
  for (const action of props.report?.actions ?? []) {
    if (!groups.has(action.gapId)) groups.set(action.gapId, [])
    groups.get(action.gapId).push(action.description)
  }
  return groups
})
</script>

<template>
  <section class="review-panel" aria-label="人工复核" :aria-busy="loading">
    <div class="row">
      <h4>调查报告 <small v-if="report">v{{ report.version }}</small></h4>
      <span v-if="review">{{ reviewStatusLabels[review.status] ?? review.status }}</span>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">正在加载调查报告…</p>
    <p v-else-if="!report">调查完成后可在这里查看报告并复核。</p>
    <template v-else>
      <p v-if="!report.claims.length && !report.gaps.length && !report.actions.length">本次调查没有结论或补证建议。</p>
      <p v-if="review?.reviewedBy">{{ review.reviewedBy }} · <time :datetime="review.reviewedAt">{{ new Date(review.reviewedAt).toLocaleString('zh-CN') }}</time></p>
      <p v-if="review?.note">{{ review.note }}</p>
      <InvestigationTrace v-if="report.trace" :report="report" @inspect="$emit('inspect', $event)" />
      <template v-if="report.claims.length">
        <h5>结论与引文</h5>
        <ul>
          <li v-for="(claim, index) in report.claims" :key="index">
            {{ claim.text }}
            <ul class="citations">
              <li v-for="citation in claim.citations" :key="citation.evidenceId + ':' + citation.version">
                <button type="button" class="ghost" :title="citation.evidenceId"
                  @click="$emit('inspect', citation.evidenceId)">核对原件 · 证据 <code>{{ citation.evidenceId.slice(0, 8) }}</code> · 版本 {{ citation.version }}</button>
                <button type="button" class="ghost" aria-haspopup="dialog"
                  @click="$emit('cite', { citation, claim: claim.text })">查看识别文本</button>
              </li>
            </ul>
          </li>
        </ul>
      </template>
      <template v-if="report.gaps.length">
        <h5>证据缺口与补证建议</h5>
        <ul>
          <li v-for="gap in report.gaps" :key="gap.id">{{ gap.description }}
            <p v-for="(action, index) in actionsByGap.get(gap.id)" :key="index" class="muted">{{ action }}</p>
          </li>
        </ul>
      </template>
    </template>
  </section>
</template>

<style scoped>
.review-panel { margin-top: 16px; background: var(--paper); padding: 20px; border-radius: var(--radius); max-inline-size: calc(var(--reading-width) + 40px); }
h4, p, h5 { margin: 0; }
.row { justify-content: space-between; }
.row span { padding: 2px 8px; border-radius: var(--radius); color: var(--text-accent); background: var(--tint); font: var(--type-caption); }
h5 { margin: 20px 0 8px; color: var(--text-secondary); font: var(--type-nav); }
p { white-space: pre-line; }
p + p { margin-top: 12px; }
.review-panel > ul { margin: 0; padding-inline-start: 1.25rem; list-style: disc; }
.review-panel > ul > li { white-space: pre-line; overflow-wrap: anywhere; }
.review-panel > ul > li + li { margin-top: 10px; }
.citations { color: var(--text-accent); font: var(--type-caption); margin: 4px 0 0; padding: 0; list-style: none; }
.citations button { font: inherit; padding: 2px 4px; }
.citations li { display: flex; align-items: center; flex-wrap: wrap; gap: 4px; }
.citations li + li { margin-top: 2px; }
.citations code { color: inherit; background: transparent; padding: 0; font: var(--type-code); }
</style>
