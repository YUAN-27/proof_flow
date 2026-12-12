<script setup>
import { reviewStatusLabels } from './reviewApi.js'

defineProps({
  report: { type: Object, default: null },
  review: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})
</script>

<template>
  <section class="review-panel" aria-label="人工复核" :aria-busy="loading">
    <h4>人工复核</h4>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">正在加载调查报告…</p>
    <p v-else-if="!report">调查完成后可在这里查看报告并复核。</p>
    <template v-else>
      <p v-if="review">{{ reviewStatusLabels[review.status] ?? review.status }}</p>
      <template v-if="report.claims.length">
        <h5>结论与引文</h5>
        <ul>
          <li v-for="(claim, index) in report.claims" :key="index">
            {{ claim.text }}
            <ul class="citations">
              <li v-for="citation in claim.citations" :key="citation.evidenceId + ':' + citation.version">
                {{ citation.evidenceId }} · 版本 {{ citation.version }}
              </li>
            </ul>
          </li>
        </ul>
      </template>
      <template v-if="report.gaps.length">
        <h5>证据缺口</h5>
        <ul><li v-for="gap in report.gaps" :key="gap.id">{{ gap.description }}</li></ul>
      </template>
      <template v-if="report.actions.length">
        <h5>建议补证</h5>
        <ul><li v-for="(action, index) in report.actions" :key="index">{{ action.description }}</li></ul>
      </template>
    </template>
  </section>
</template>

<style scoped>
.review-panel { margin-top: 1rem; }
h4, p, h5 { margin: 0; }
h5 { margin-top: .65rem; }
p, .citations { color: #536278; font-size: .875rem; }
ul { margin: .3rem 0; padding-left: 1.25rem; }
li { overflow-wrap: anywhere; }
</style>
