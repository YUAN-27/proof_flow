import { requestCaseApi } from '../cases/caseApi.js'

/** @typedef {'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED'} RunStatus */
/** @typedef {'TOOL_ERROR' | 'VERIFICATION_FAILED' | 'INTERNAL_ERROR'} RunErrorCode */
/** @typedef {{ id: string, caseId: string, status: RunStatus, evidenceSetVersion: number, createdAt: string, errorCode?: RunErrorCode, progress?: InvestigationTrace }} InvestigationRun */
/** @typedef {{ items: InvestigationRun[], hasMore: boolean }} InvestigationRunPage */
/** @typedef {{ evidenceId: string, version: number }} EvidenceCitation */
/** @typedef {{ text: string, citations: EvidenceCitation[] }} Claim */
/** @typedef {{ id: string, description: string }} Gap */
/** @typedef {{ type: 'request_evidence', gapId: string, description: string }} RequestEvidenceAction */
/** @typedef {{ planner: 'RULES' | 'MODEL', caseVersion: number, evidenceSetVersion: number, evidenceCount: number, reads: EvidenceCitation[] }} InvestigationTrace */
/** @typedef {{ runId: string, version: number, claims: Claim[], gaps: Gap[], actions: RequestEvidenceAction[], trace?: InvestigationTrace }} InvestigationReport */

export const runStatusLabels = {
  QUEUED: '等待运行',
  RUNNING: '调查中',
  SUCCEEDED: '调查完成',
  FAILED: '调查失败',
}

export const runErrorLabels = {
  TOOL_ERROR: '调查工具未能完成请求。',
  VERIFICATION_FAILED: '报告包含未通过核验的证据引用。',
  INTERNAL_ERROR: '调查运行失败。',
}

const problemMessages = new Map([
  ['EXTRACTION_PENDING', '附件识别尚未完成，完成后会自动启动调查。'],
  ['INVALID_REQUEST', '请求参数有误，请检查后重试。'],
  ['CASE_NOT_FOUND', '没有找到此工单。'],
  ['RUN_NOT_FOUND', '没有找到此调查运行。'],
  ['REPORT_NOT_READY', '调查报告尚未生成。'],
  ['VERSION_CONFLICT', '报告或复核记录已有更新，请刷新后重试。'],
  ['REVIEW_ALREADY_DECIDED', '此报告已经复核。'],
  ['STORAGE_UNAVAILABLE', '调查服务暂不可用，请稍后重试。'],
])

export function investigationErrorMessage(error) {
  if (error?.status === 401) return '凭据无效或会话已过期。'
  if (error?.status === 403) return '当前会话无法执行此操作。'
  return problemMessages.get(error?.code) ?? '未收到有效的调查服务响应。'
}

function runsPath(caseId) {
  return '/' + encodeURIComponent(caseId) + '/investigation-runs'
}

export function investigationRunPath(caseId, runId) {
  return runsPath(caseId) + '/' + encodeURIComponent(runId)
}

/** @returns {Promise<InvestigationRunPage>} */
export function listInvestigationRuns(credential, caseId, { limit = 25, offset = 0, signal } = {}) {
  const query = new URLSearchParams({ limit, offset })
  return requestCaseApi(runsPath(caseId) + '?' + query, credential, { signal })
}

/** @returns {Promise<InvestigationRun>} */
export function createInvestigationRun(credential, caseId, idempotencyKey, signal) {
  return requestCaseApi(runsPath(caseId), credential, {
    method: 'POST',
    headers: { 'Idempotency-Key': idempotencyKey },
    signal,
  })
}

/** @returns {Promise<InvestigationRun>} */
export function readInvestigationRun(credential, caseId, runId, signal) {
  return requestCaseApi(investigationRunPath(caseId, runId), credential, { signal })
}

/** @returns {Promise<InvestigationReport>} */
export function readInvestigationReport(credential, caseId, runId, signal) {
  return requestCaseApi(investigationRunPath(caseId, runId) + '/report', credential, { signal })
}

export function readCitationText(credential, caseId, report, citation, signal) {
  const path = investigationRunPath(caseId, report.runId) + '/report/citations/' +
    encodeURIComponent(citation.evidenceId) + '/versions/' + citation.version
  return requestCaseApi(path + '?reportVersion=' + report.version, credential, { signal })
}
