import { describe, expect, it } from 'vitest'
import { CaseApiError } from '../../src/cases/caseApi.js'
import {
  acceptsReviewResult, buildSubmission, canSubmitReview, maxNoteChars, matchesReport,
  noteLength, reviewAttemptFailure, uncertainReviewMessage,
} from '../../src/review/reviewRules.js'
import { makeReport, makeReview, runId } from './fixtures.js'

const submittable = { review: makeReview(), decision: 'APPROVED', note: '', busy: false, error: '' }

describe('人工复核规则', () => {
  it('按码点统计去空格后的意见长度', () => {
    expect(noteLength('  请补充签收底单。  ')).toBe(8)
    expect(noteLength('𐐷𐐷')).toBe(2)
    expect(noteLength('　')).toBe(0)
    expect(noteLength('字'.repeat(2001))).toBe(2001)
  })

  it('要求报告与复核记录指向同一运行且版本互相匹配', () => {
    const report = makeReport({ version: 4 })
    const review = makeReview({ reportVersion: 4, version: 7 })
    expect(matchesReport(runId, report, review)).toBe(true)
    expect(matchesReport(runId, report, { ...review, reportVersion: 3 })).toBe(false)
    expect(matchesReport(runId, { ...report, version: 5 }, review)).toBe(false)
    expect(matchesReport(runId, { ...report, runId: 'other' }, review)).toBe(false)
    expect(matchesReport(runId, report, { ...review, runId: 'other' })).toBe(false)
    expect(matchesReport(runId, { ...report, version: 2 ** 53 }, review)).toBe(false)
  })

  it('仅在待复核、已选择决定且无进行中请求时开放提交', () => {
    expect(canSubmitReview(submittable)).toBe(true)
    expect(canSubmitReview({ ...submittable, review: makeReview({ status: 'APPROVED' }) })).toBe(false)
    expect(canSubmitReview({ ...submittable, review: null })).toBe(false)
    expect(canSubmitReview({ ...submittable, decision: '' })).toBe(false)
    expect(canSubmitReview({ ...submittable, busy: true })).toBe(false)
    expect(canSubmitReview({ ...submittable, error: 'boom' })).toBe(false)
  })

  it('按上限校验意见长度', () => {
    expect(canSubmitReview({ ...submittable, note: '字'.repeat(maxNoteChars) })).toBe(true)
    expect(canSubmitReview({ ...submittable, note: '字'.repeat(maxNoteChars + 1) })).toBe(false)
  })

  it.each([
    ['并发冲突', new CaseApiError(409, 'VERSION_CONFLICT')],
    ['重复决定', new CaseApiError(409, 'REVIEW_ALREADY_DECIDED')],
    ['服务不可用', new CaseApiError(503, 'STORAGE_UNAVAILABLE')],
    ['请求超时', new DOMException('timeout', 'TimeoutError')],
    ['传输失败', new TypeError('fetch failed')],
  ])('%s：提交后锁定表单，必须显式重新加载', (_label, cause) => {
    const failure = reviewAttemptFailure(cause)
    expect(failure.message).toBeTruthy()
    expect(canSubmitReview({ ...submittable, error: failure.message })).toBe(false)
  })

  it('冲突保留当前报告，凭据或工单失效才清空画面', () => {
    expect(reviewAttemptFailure(new CaseApiError(409, 'VERSION_CONFLICT')).clears).toBe(false)
    expect(reviewAttemptFailure(new TypeError('fetch failed')).clears).toBe(false)
    expect(reviewAttemptFailure(new CaseApiError(401)).clears).toBe(true)
    expect(reviewAttemptFailure(new CaseApiError(403)).clears).toBe(true)
    expect(reviewAttemptFailure(new CaseApiError(404)).clears).toBe(true)
  })

  it('结果未知时使用可区分的提示文案', () => {
    expect(reviewAttemptFailure(new TypeError('fetch failed')).message).toBe(uncertainReviewMessage)
    expect(reviewAttemptFailure(new CaseApiError(409, 'VERSION_CONFLICT')).message)
      .toBe('报告或复核记录已有更新，请刷新后重试。')
  })

  it('提交体携带两个版本并省略空意见', () => {
    const report = makeReport({ version: 4 })
    const review = makeReview({ reportVersion: 4, version: 7 })
    expect(buildSubmission(report, review, 'CHANGES_REQUESTED', '   ')).toEqual({
      reportVersion: 4, expectedVersion: 7, decision: 'CHANGES_REQUESTED',
    })
    expect(buildSubmission(report, review, 'APPROVED', '  同意结论  ').note).toBe('同意结论')
  })

  it('只接受与所提交决定一致且仍匹配当前报告的响应', () => {
    const report = makeReport({ version: 4 })
    const review = makeReview({ reportVersion: 4, version: 7 })
    const submission = buildSubmission(report, review, 'APPROVED', '')
    expect(acceptsReviewResult(runId, report, submission, { ...review, version: 8, status: 'APPROVED' })).toBe(true)
    expect(acceptsReviewResult(runId, report, submission, { ...review, version: 8, status: 'CHANGES_REQUESTED' })).toBe(false)
    expect(acceptsReviewResult(runId, report, submission, { ...review, reportVersion: 3, status: 'APPROVED' })).toBe(false)
    expect(acceptsReviewResult(runId, report, submission, { ...review, status: 'PENDING' })).toBe(false)
    expect(acceptsReviewResult(runId, report, submission, null)).toBe(false)
  })
})
