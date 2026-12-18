import { investigationErrorMessage } from '../runs/investigationApi.js'
import { validDecision } from '../ui/registry.js'

export const maxNoteChars = 2000

export const uncertainReviewMessage = '未能确认复核结果，请重新加载后核对。'
export const mismatchedReviewMessage = '复核结果与提交内容不符，请重新加载。'

// Counted by code point so astral characters and CJK match the server's 2,000 char bound.
export function noteLength(note) {
  return Array.from(note.trim()).length
}

// A review only belongs to the report it was read with; both sides must be whole versions.
export function matchesReport(runId, document, record) {
  return document.runId === runId && record.runId === runId &&
    document.version === record.reportVersion &&
    Number.isSafeInteger(document.version) && Number.isSafeInteger(record.version)
}

export function buildSubmission(report, review, decision, note) {
  const trimmed = note.trim()
  return {
    reportVersion: report.version,
    expectedVersion: review.version,
    decision,
    ...(trimmed && { note: trimmed }),
  }
}

// Any error latches the form closed until an explicit reload: a conflict or an unconfirmed write
// must never be replayed blind.
export function canSubmitReview({ review, decision, note, busy, error }) {
  return review?.status === 'PENDING' && Boolean(decision) &&
    !busy && !error && noteLength(note) <= maxNoteChars
}

export function reviewAttemptFailure(cause) {
  return {
    // Expired or missing scope invalidates everything currently on screen.
    clears: [401, 403, 404].includes(cause.status),
    message: cause.status ? investigationErrorMessage(cause) : uncertainReviewMessage,
  }
}

// A write response is only trusted when it still describes the report on screen and records the
// decision the operator actually made.
export function acceptsReviewResult(runId, report, submission, result) {
  return validDecision({ report, review: result }) &&
    matchesReport(runId, report, result) && result.status === submission.decision
}
