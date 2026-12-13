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
</script>

<template>
  <section class="review-panel" aria-label="人工复核" :aria-busy="busy">
    <div class="heading">
      <h4>调查报告<span v-if="report"> v{{ report.version }}</span></h4>
      <button type="button" :disabled="busy" @click="refresh">重新加载</button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="loading" role="status">正在加载调查报告…</p>
    <template v-else-if="report">
      <p role="status">人工复核 · {{ reviewStatusLabels[review.status] ?? review.status }}</p>
      <p v-if="!report.claims.length">这份报告没有可引用的结论。</p>
      <template v-if="report.claims.length">
        <h5>结论与引文</h5>
        <p>识别文字可能有误。请核对原件中的序列号和单号，PDF 将直接下载。</p>
        <ul>
          <li v-for="(claim, index) in report.claims" :key="index">
            {{ claim.text }}
            <ul class="citations">
              <li v-for="citation in claim.citations" :key="citation.evidenceId + ':' + citation.version">
                <button type="button" :title="citation.evidenceId" @click="emit('inspect', citation.evidenceId)">
                  核对原件 · {{ citation.evidenceId.slice(0, 8) }} · 版本 {{ citation.version }}
                </button>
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
            <span :class="{ invalid: noteLength > 2000 }">{{ noteLength }} / 2000 字</span>
            <button class="primary" type="submit" :disabled="!canSubmit">
              {{ saving ? '提交中…' : '提交复核' }}
            </button>
          </div>
        </fieldset>
      </form>
      <template v-else>
        <h5>复核记录</h5>
        <p>{{ review.reviewedBy }} · {{ new Date(review.reviewedAt).toLocaleString('zh-CN') }}</p>
        <p v-if="review.note" class="saved-note">{{ review.note }}</p>
      </template>
    </template>
  </section>
</template>

<style scoped>
.review-panel { margin-top: 1rem; border-top: 1px solid #dbe3ed; padding-top: 1rem; font-size: .9rem; }
.heading, .submit-row { display: flex; justify-content: space-between; align-items: center; gap: .5rem; }
.heading { margin-bottom: .5rem; }
fieldset { margin: 1rem 0 0; padding: 0; border: 0; min-width: 0; }
legend { font-weight: 600; padding: 0 0 .4rem; }
label + label { margin-left: .75rem; }
.note { display: grid; gap: .35rem; margin: .75rem 0 .4rem; }
textarea { box-sizing: border-box; width: 100%; padding: .6rem; border: 1px solid #aab8c9; border-radius: .4rem; font: inherit; resize: vertical; }
.saved-note { white-space: pre-wrap; }
.submit-row { color: #536278; font-size: .875rem; }
.primary { color: #fff; background: #174782; border-color: #174782; }
[role="alert"], .invalid { color: #852c23; }
h4, p, h5 { margin: 0; }
h5 { margin-top: .65rem; }
p, .citations { color: #536278; font-size: .875rem; }
ul { margin: .3rem 0; padding-left: 1.25rem; }
li, p { overflow-wrap: anywhere; }
</style>
