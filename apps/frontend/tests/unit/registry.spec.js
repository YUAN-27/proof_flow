import { describe, expect, it } from 'vitest'
import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { RegistryPanel, matchesCitation, validDecision, validRuns, validRunsFor } from '../../src/ui/registry.js'
import {
  caseId, evidenceId, makeReport, makeReview, makeRun, otherEvidenceId,
} from './fixtures.js'

const rejectedMessage = '返回的数据不符合展示规范，请刷新后重试。'

function render(kind, data) {
  return renderToString(createSSRApp(RegistryPanel, { kind, data }))
}

const renderRuns = runs => render('runs', { runs })
const renderReport = (report, review) => render('report', { report, review })
const reportIsValid = report => validDecision({ report, review: makeReview() })

describe('Registry 动态组件安全边界', () => {
  it('只接受当前工单、调查、报告和引文的精确版本，识别结果只按文本渲染', async () => {
    const report = makeReport()
    const ref = report.claims[0].citations[0]
    const source = { caseId, runId: report.runId, reportVersion: 1, ...ref, filename: '订单.pdf',
      extractedAt: '2026-12-15T00:00:00Z', text: '<script>test()</script>' }
    expect(matchesCitation(source, caseId, report, ref)).toBe(true)
    for (const change of [{ caseId: otherEvidenceId }, { runId: otherEvidenceId }, { reportVersion: 2 },
      { evidenceId: otherEvidenceId }, { version: 1 }, { text: ' ' }, { html: 'invalid' }]) {
      expect(matchesCitation({ ...source, ...change }, caseId, report, ref)).toBe(false)
    }
    const html = await render('citation', { source, claim: '核对序列号' })
    expect(html).toContain('&lt;script&gt;test()&lt;/script&gt;')
    expect(html).not.toContain('<script>')
  })

  it('接受合法运行数据并渲染白名单组件与本地排版', async () => {
    expect(validRuns([makeRun(), makeRun({ status: 'FAILED', errorCode: 'TOOL_ERROR' })])).toBe(true)
    const html = await renderRuns([makeRun()])
    expect(html).toContain('aria-label="调查运行"')
    expect(html).toContain('workspace-type')
    expect(html).toContain('调查完成')
  })

  it('拒绝未登记的组件名并展示可读错误', async () => {
    const html = await render('InvestigationRunsPanel', { runs: [makeRun()] })
    expect(html).toContain('role="alert"')
    expect(html).toContain(rejectedMessage)
    expect(html).not.toContain('aria-label="调查运行"')
  })

  it('拒绝面板数据中的额外字段，不允许覆盖样式或注入事件', async () => {
    const html = await render('runs', { runs: [makeRun()], class: 'pwned', onSelect: 'alert(1)' })
    expect(html).toContain(rejectedMessage)
    expect(html).not.toContain('pwned')
  })

  it.each([
    ['运行行内多出字段', [makeRun({ onClick: 'alert(1)' })]],
    ['未知状态', [makeRun({ status: 'DONE' })]],
    ['非 UUID 的运行编号', [makeRun({ id: '</script>' })]],
    ['负数证据集版本', [makeRun({ evidenceSetVersion: -1 })]],
    ['非整数证据集版本', [makeRun({ evidenceSetVersion: 1.5 })]],
    ['无法解析的时间', [makeRun({ createdAt: 'yesterday' })]],
    ['失败但缺少错误码', [makeRun({ status: 'FAILED' })]],
    ['成功却带错误码', [makeRun({ errorCode: 'TOOL_ERROR' })]],
    ['未登记的错误码', [makeRun({ status: 'FAILED', errorCode: 'NOPE' })]],
    ['runs 不是数组', 'nope'],
  ])('拒绝非法运行数据：%s', async (_label, runs) => {
    expect(validRuns(runs)).toBe(false)
    expect(await renderRuns(runs)).toContain(rejectedMessage)
  })

  it('把 runs 为 null 当作接口未接入而非错误', async () => {
    expect(await renderRuns(null)).toContain('调查运行接口待接入')
  })

  it('拒绝属于其他工单的运行', () => {
    expect(validRunsFor(caseId, [makeRun()])).toBe(true)
    expect(validRunsFor(caseId, [makeRun({ caseId: otherEvidenceId })])).toBe(false)
  })

  const trace = {
    planner: 'RULES', caseVersion: 1, evidenceSetVersion: 4, evidenceCount: 3,
    reads: [{ evidenceId: otherEvidenceId, version: 1 }, { evidenceId, version: 2 }],
  }
  it('运行中只展示同一快照的已完成读取，不提前标注引文核验或缺口', async () => {
    const live = makeRun({ status: 'RUNNING', evidenceSetVersion: 4, progress: trace })
    expect(validRuns([live])).toBe(true)
    expect(validRuns([{ ...live, status: 'SUCCEEDED' }])).toBe(false)
    expect(validRuns([{ ...live, evidenceSetVersion: 5 }])).toBe(false)
    const html = await render('progress', { progress: trace })
    expect(html).toContain('已读 2/3 份')
    expect(html).not.toMatch(/完成引文核验|未引用|请人工核对/)
    expect(await render('progress', { progress: { ...trace, text: '原文' } })).toContain(rejectedMessage)
  })
  it('按读取顺序展示实际使用的证据，并标记未读与未引用', async () => {
    const html = await renderReport(makeReport({ trace }), makeReview())
    expect(html.indexOf(otherEvidenceId)).toBeLessThan(html.indexOf(evidenceId))
    expect(html).toContain('用于结论 1')
    expect(html).toContain('未引用')
    expect(html).toContain('还有 1 份未读取')
    expect(await renderReport(makeReport(), makeReview())).not.toContain('调查步骤')
  })

  it.each([
    ['附带原始工具数据', makeReport({ trace: { ...trace, result: '原文' } })],
    ['未知规划器', makeReport({ trace: { ...trace, planner: 'custom' } })],
    ['超出清单数量', makeReport({ trace: { ...trace, evidenceCount: 1 } })],
    ['读取重复', makeReport({ trace: { ...trace, reads: [...trace.reads, trace.reads[1]] } })],
    ['引用未读版本', makeReport({ trace: { ...trace, reads: [{ evidenceId, version: 1 }] } })],
    ['结论缺少引文', makeReport({ claims: [{ text: '结论', citations: [] }] })],
    ['重复引用同一证据版本', makeReport({
      claims: [{ text: '结论', citations: [{ evidenceId, version: 2 }, { evidenceId, version: 2 }] }],
    })],
    ['证据编号不是 UUID', makeReport({
      claims: [{ text: '结论', citations: [{ evidenceId: '../evidence/1', version: 2 }] }],
    })],
    ['引文版本为 0', makeReport({
      claims: [{ text: '结论', citations: [{ evidenceId, version: 0 }] }],
    })],
    ['补证建议指向未声明的 gap', makeReport({
      actions: [{ type: 'request_evidence', gapId: 'ghost', description: '补充材料' }],
    })],
    ['重复的 gap 编号', makeReport({
      gaps: [{ id: 'box', description: '甲' }, { id: 'box', description: '乙' }],
    })],
    ['未登记的建议类型', makeReport({
      actions: [{ type: 'close_case', gapId: 'box', description: '直接结案' }],
    })],
    ['结论不是字符串', makeReport({ claims: [{ text: 42, citations: [{ evidenceId, version: 2 }] }] })],
  ])('拒绝不合规报告：%s', (_label, report) => {
    expect(reportIsValid(report)).toBe(false)
  })

  it('允许同一证据的不同版本作为独立引文', () => {
    expect(reportIsValid(makeReport({
      claims: [{
        text: '结论',
        citations: [{ evidenceId, version: 2 }, { evidenceId, version: 3 },
          { evidenceId: otherEvidenceId, version: 2 }],
      }],
    }))).toBe(true)
  })

  it('要求复核记录与报告同时齐备且版本为正整数', () => {
    expect(validDecision({ report: makeReport(), review: null })).toBe(false)
    expect(validDecision({ report: null, review: makeReview() })).toBe(false)
    expect(reportIsValid(makeReport({ version: 0 }))).toBe(false)
    expect(validDecision({ report: makeReport(), review: makeReview({ version: 1.5 }) })).toBe(false)
    expect(validDecision({ report: makeReport(), review: makeReview() })).toBe(true)
  })

  it('拒绝越界的复核字段', () => {
    expect(validDecision({ report: makeReport(), review: makeReview({ status: 'REJECTED' }) })).toBe(false)
    expect(validDecision({ report: makeReport(), review: makeReview({ reviewedAt: 'yesterday' }) })).toBe(false)
    expect(validDecision({ report: makeReport(), review: makeReview({ note: '' }) })).toBe(false)
  })

  it('对报告文本做转义而不是注入 HTML', async () => {
    const report = makeReport({
      claims: [{ text: '<img src=x onerror=alert(1)>', citations: [{ evidenceId, version: 2 }] }],
      gaps: [{ id: 'box', description: '<script>alert(1)</script>' }],
      actions: [{ type: 'request_evidence', gapId: 'box', description: '" onmouseover="alert(1)' }],
    })
    const html = await renderReport(report, makeReview())
    expect(html).not.toContain('<img')
    expect(html).not.toContain('<script')
    expect(html).not.toContain('onmouseover="')
    expect(html).toContain('&lt;img src=x onerror=alert(1)&gt;')
    expect(html).toContain('&lt;script&gt;alert(1)&lt;/script&gt;')
  })

  it('由 Registry 而非数据决定阅读排版', async () => {
    const html = await renderReport(makeReport({ claims: [], gaps: [], actions: [] }), makeReview())
    expect(html).toContain('class="review-panel reading"')
    expect(html).toContain('本次调查没有结论或补证建议')
    const injected = await render('report', {
      report: makeReport(), review: makeReview(), typography: 'workspace-type', target: '_blank',
    })
    expect(injected).toContain(rejectedMessage)
  })

  it('渲染已复核结论与引文入口', async () => {
    const html = await renderReport(makeReport(), makeReview({
      status: 'CHANGES_REQUESTED', version: 2, reviewedBy: '林晓',
      reviewedAt: '2026-12-13T03:00:00Z', note: '请补充签收底单。',
    }))
    expect(html).toContain('需补充')
    expect(html).toContain('请补充签收底单。')
    expect(html).toContain(`title="${evidenceId}"`)
    expect(html).toContain('版本 2')
    expect(html).toContain('核对原件')
  })
})
