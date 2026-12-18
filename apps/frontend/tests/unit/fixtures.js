export const caseId = '11111111-2222-3333-4444-555555555555'
export const runId = '20b0c535-76c2-445f-84c2-05aeceaacc81'
export const evidenceId = 'af261be9-76c2-445f-84c2-05aeceaacc81'
export const otherEvidenceId = '61db1ec2-76c2-445f-84c2-05aeceaacc81'

export const uuidPattern = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i

export function makeRun(overrides = {}) {
  return {
    id: runId,
    caseId,
    createdAt: '2026-12-13T02:00:00Z',
    status: 'SUCCEEDED',
    evidenceSetVersion: 3,
    ...overrides,
  }
}

export function makeReport(overrides = {}) {
  return {
    runId,
    version: 1,
    claims: [{ text: '退回设备的序列号与出库记录末四位不一致。', citations: [{ evidenceId, version: 2 }] }],
    gaps: [{ id: 'box', description: '缺少退货包裹的开箱视频与完整运单号特写。' }],
    actions: [{ type: 'request_evidence', gapId: 'box', description: '请仓库补充带运单号的开箱照片。' }],
    ...overrides,
  }
}

export function makeReview(overrides = {}) {
  return {
    runId,
    version: 1,
    reportVersion: 1,
    status: 'PENDING',
    ...overrides,
  }
}
