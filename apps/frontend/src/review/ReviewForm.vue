<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { investigationErrorMessage, readInvestigationReport } from '../runs/investigationApi.js'
import { readInvestigationReview, submitInvestigationReview } from './reviewApi.js'
import {
  acceptsReviewResult, buildSubmission, canSubmitReview, matchesReport, maxNoteChars,
  mismatchedReviewMessage, noteLength as countNote, reviewAttemptFailure,
} from './reviewRules.js'

import { RegistryPanel, validDecision } from '../ui/registry.js'
import CitationDialog from './CitationDialog.vue'

const props = defineProps({
  caseId: { type: String, required: true },
  runId: { type: String, required: true },
  draft: { type: Object, default: null },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['inspect', 'draft'])
const report = ref(null)
const review = ref(null)
const selection = ref(null)
const decision = ref('')
const note = ref('')
watch([decision, note], ([choice, text]) => {
  if (review.value?.status !== 'PENDING') return
  emit('draft', props.runId, choice || text ? {
    reportVersion: report.value.version, reviewVersion: review.value.version,
    decision: choice, note: text,
  } : null)
})
const noteLength = computed(() => countNote(note.value))
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const busy = computed(() => loading.value || saving.value)
const canSubmit = computed(() => canSubmitReview({
  review: review.value, decision: decision.value, note: note.value,
  busy: busy.value, error: error.value,
}))

const requests = new AbortController()
const { signal } = requests
onUnmounted(() => requests.abort())
onMounted(refresh)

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
    if (!validDecision({ report: document, review: record })) {
      error.value = '返回的数据不符合展示规范，请刷新后重试。'
      report.value = review.value = null
      return
    }
    if (!matchesReport(props.runId, document, record)) {
      error.value = '报告与复核版本不一致，请重新加载。'
      report.value = review.value = null
      return
    }
    const draft = props.draft
    if (record.status === 'PENDING' && draft?.reportVersion === document.version &&
        draft.reviewVersion === record.version) {
      decision.value = draft.decision
      note.value = draft.note
    } else {
      emit('draft', props.runId, null)
      decision.value = ''
      note.value = ''
    }
    report.value = document
    review.value = record
  } catch (cause) {
    if (signal.aborted) return
    if ([401, 403, 404].includes(cause.status)) emit('draft', props.runId, null)
    report.value = review.value = null
    error.value = investigationErrorMessage(cause)
  } finally {
    loading.value = false
  }
}

function closeCitation(stale, reload) {
  selection.value = null
  if (stale) error.value = '报告版本已变化，请重新加载后再复核。'
  if (reload) refresh()
}

async function submit() {
  if (!canSubmit.value) return
  const submission = buildSubmission(report.value, review.value, decision.value, note.value)
  saving.value = true
  try {
    const result = await submitInvestigationReview(props.credential, props.caseId, props.runId, submission, signal)
    if (signal.aborted) return
    if (!acceptsReviewResult(props.runId, report.value, submission, result)) {
      error.value = mismatchedReviewMessage
      return
    }
    review.value = result
    emit('draft', props.runId, null)
  } catch (cause) {
    if (signal.aborted) return
    const failure = reviewAttemptFailure(cause)
    if (failure.clears) {
      emit('draft', props.runId, null)
      report.value = review.value = null
    }
    error.value = failure.message
  } finally {
    saving.value = false
  }
}

</script>

<template>
  <div :aria-busy="busy">
    <RegistryPanel kind="report" :data="{ report, review }" :loading="loading" :error="error"
      @inspect="emit('inspect', $event)" @cite="selection = $event" />
    <CitationDialog v-if="selection && report && !error" :selection="selection" :report="report"
      :credential="credential" :case-id="caseId" @close="closeCitation" />
    <button v-if="error" type="button" :disabled="busy" @click="refresh">重新加载</button>
    <slot v-if="!credential.demo && !busy && !error && review?.status === 'CHANGES_REQUESTED'"
      name="supplement" :note="review.note" />
    <form v-if="!credential.demo && review?.status === 'PENDING'" @submit.prevent="submit">
      <fieldset :disabled="busy || !!error">
        <legend>复核决定</legend>
        <label v-for="choice in ['APPROVED', 'CHANGES_REQUESTED']" :key="choice">
          <input v-model="decision" type="radio" name="decision" :value="choice" required>
          {{ choice === 'APPROVED' ? '通过' : '需补充' }}
        </label>
        <label class="note">
          复核意见（选填）
          <textarea v-model="note" rows="3" :aria-invalid="noteLength > maxNoteChars" />
        </label>
        <div class="submit-row">
          <span :class="{ 'failure': noteLength > maxNoteChars }">{{ noteLength }} / {{ maxNoteChars }} 字</span>
          <button class="primary" type="submit" :disabled="!canSubmit">
            {{ saving ? '提交中…' : '提交复核' }}
          </button>
        </div>
      </fieldset>
    </form>
  </div>
</template>

<style scoped>
fieldset { margin: 16px 0; padding: 0; border: 0; min-width: 0; }
legend { padding: 0 0 8px; font: var(--type-component); }
label { display: inline-flex; align-items: center; gap: 4px; margin-right: 16px; }
input[type=radio] { width: auto; accent-color: var(--accent); }
.note { display: grid; margin: 12px 0; }
.submit-row { display: flex; align-items: center; justify-content: space-between; }
.failure { color: var(--danger); }
span { font: var(--type-caption); color: var(--text-tertiary); }
</style>
