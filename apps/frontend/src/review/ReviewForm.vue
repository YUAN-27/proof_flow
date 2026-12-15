<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { investigationErrorMessage, readInvestigationReport } from '../runs/investigationApi.js'
import { readInvestigationReview, submitInvestigationReview } from './reviewApi.js'

import { RegistryPanel, validDecision } from '../ui/registry.js'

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
    if (!validDecision({ report: document, review: record })) {
      error.value = '返回的数据不符合展示规范，请刷新后重试。'
      report.value = review.value = null
      return
    }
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
    if (!validDecision({ report: report.value, review: result }) ||
        !matchesReport(report.value, result) || result.status !== submission.decision) {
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
  <div :aria-busy="busy">
    <RegistryPanel kind="report" :data="{ report, review }" :loading="loading" :error="error"
      @inspect="emit('inspect', $event)" />
    <button v-if="error" type="button" :disabled="busy" @click="refresh">重新加载</button>
    <form v-if="!credential.demo && review?.status === 'PENDING'" @submit.prevent="submit">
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
          <span :class="{ 'failure': noteLength > 2000 }">{{ noteLength }} / 2000 字</span>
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
