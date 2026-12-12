import { requestCaseApi } from '../cases/caseApi.js'
import { investigationRunPath } from '../runs/investigationApi.js'

/** @typedef {'APPROVED' | 'CHANGES_REQUESTED'} ReviewDecision */
/** @typedef {{ runId: string, reportVersion: number, version: number, status: 'PENDING' | ReviewDecision, reviewedAt?: string, reviewedBy?: string, note?: string }} InvestigationReview */
/** @typedef {{ reportVersion: number, expectedVersion: number, decision: ReviewDecision, note?: string }} ReviewSubmission */

export const reviewStatusLabels = {
  PENDING: '待复核',
  APPROVED: '已通过',
  CHANGES_REQUESTED: '需补充',
}

function reviewPath(caseId, runId) {
  return investigationRunPath(caseId, runId) + '/review'
}

/** @returns {Promise<InvestigationReview>} */
export function readInvestigationReview(credential, caseId, runId, signal) {
  return requestCaseApi(reviewPath(caseId, runId), credential, { signal })
}

/**
 * @param {ReviewSubmission} submission
 * @returns {Promise<InvestigationReview>}
 */
export function submitInvestigationReview(credential, caseId, runId, submission, signal) {
  return requestCaseApi(reviewPath(caseId, runId), credential, {
    method: 'PUT',
    body: submission,
    signal,
  })
}
