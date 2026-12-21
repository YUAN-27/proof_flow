const { chromium } = require('playwright')
const { PNG } = require('pngjs')
const fs = require('node:fs')
const assert = require('node:assert/strict')
const path = require('node:path')
const out = process.env.PF_SNAPSHOTS
assert(out, 'Set PF_SNAPSHOTS to the directory of reviewed screenshots')
fs.mkdirSync(out, { recursive: true })
const update = process.argv.includes('--update')
const id = '20b0c535-76c2-445f-84c2-05aeceaacc81'
const items = [
  '退货商品序列号与发货记录不符', '包裹签收后发现配件缺失', '物流延误导致退款争议', '外包装破损，申请换货',
  '退回货物与原订单型号不符', '客户反馈耳机无法充电', '退款到账金额与订单不一致', '同一订单重复扣款',
  '赠品未随订单发出', '商品保修期限核对', '买家未收到退换货运单号', '快递显示签收但前台未收到包裹',
].map((title, i) => ({
  title, id: ['af261be9','d193a77e','11dc8e50','eed9c021','a9816cb2','4c05f602','61db1ec2','cb3349d5','a6641398','0527af64','99657fed','c200c220'][i] + id.slice(8),
  status: ['IN_REVIEW', 'OPEN', 'CLOSED', 'OPEN'][i % 4], version: 2,
  description: '买家表示退回的是原商品。仓库验收时发现序列号不一致，需核对发货照片与退货开箱记录。',
}))
const createdAt = '2026-12-13T02:00:00Z'
const report = {
  runId: id, version: 1,
  claims: [
    { text: '出库记录与验收单上的“序列号”末四位不一致，退回设备疑似非原订单发货商品。', citations: [{ evidenceId: id, version: 2 }] },
    { text: '物流签收时间早于仓库验收记录 18 小时，外包装存在明显破损痕迹。', citations: [{ evidenceId: id, version: 2 }] },
  ],
  gaps: [
    { id: 'box', description: '缺少退货包裹开箱视频及完整运单号特写。' },
    { id: 'seal', description: '未能确认顺丰快递交接时的封签是否完好。' },
  ],
  actions: [
    { type: 'request_evidence', gapId: 'box', description: '请仓库补充带有运单号和商品标签的清晰开箱照片。' },
    { type: 'request_evidence', gapId: 'seal', description: '向物流网点调取签收底单与外箱破损证明。' },
  ],
}

async function test(browser) {
  const p = await browser.newPage({ viewport: { width: 1440, height: 900 }, timezoneId: 'Asia/Shanghai', reducedMotion: 'reduce', colorScheme: 'light' })
  p.setDefaultTimeout(4500)
  const errors = []
  p.on('pageerror', e => { console.error(e); errors.push(e) })
  let invalid = false
  let extractionReads = 0
  let submission
  let reviewVersion = 1
  let citationReads = 0
  let staleCitation = false
  let creationKey
  let polls = 0
  const manualId = items[1].id
  const nextId = items[2].id
  let supplement = false
  let newReport = false
  let reviewedId
  let posts = 0
  let release
  const fontsReady = new Promise(resolve => { release = resolve })
  await p.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    if (url.pathname.endsWith('.woff2')) await fontsReady
    const name = url.pathname.split('/').pop()
    const json = data => route.fulfill({ json: data })
    if (url.pathname.endsWith('/report/citations/' + id + '/versions/2')) {
      assert.equal(url.pathname, '/api/v1/cases/' + items[0].id + '/investigation-runs/' + id + '/report/citations/' + id + '/versions/2')
      assert.equal(url.searchParams.get('reportVersion'), '1')
      if (staleCitation) return route.fulfill({ status: 409, json: { code: 'VERSION_CONFLICT' } })
      return json({ caseId: items[0].id, runId: id, reportVersion: 1, evidenceId: id,
        version: ++citationReads === 1 ? 3 : 2, filename: '退件验收单.pdf', extractedAt: createdAt,
        text: '入库验收记录\n设备序列号 ZX805，外包装破损。\n' + '验收备注：请对照出库清单核实。\n'.repeat(14) })
    }
    if (url.pathname === '/' || url.pathname.startsWith('/assets/')) return route.fulfill({ path: 'dist' + (url.pathname === '/' ? '/index.html' : url.pathname) })
    if (name === 'me') return json({ actorId: '林晓' })
    if (name === 'csrf') return json({ headerName: 'X-Test', token: 'fixture' })
    if (name === 'health') return json({ service: 'business-api', status: 'ok' })
    if (name === 'cases') {
      const status = url.searchParams.get('status')
      const query = url.searchParams.get('q') || ''
      return json({ items: items.filter(item => (!status || item.status === status) && item.title.includes(query)), hasMore: false })
    }
    if (name === 'audit') return json([{ version: 1, operation: 'CREATED', actorId: '陈晨', occurredAt: createdAt },
      { version: 2, status: 'IN_REVIEW', previousStatus: 'OPEN', actorId: '林晓', occurredAt: createdAt }])
    if (name === 'evidence') {
      if (req.method() === 'POST') {
        posts++
        await new Promise(resolve => setTimeout(resolve, 250))
        return posts === 1 ? route.fulfill({ status: 500, json: {} }) :
          json({ id: String(posts), filename: '补充凭证.pdf', uploadedBy: '林晓', sizeBytes: 3200, contentType: 'application/pdf' })
      }
      return json(['退件验收单.pdf', '原始订单与出库记录.pdf'].map((filename, i) => ({
        filename, id: i ? 'other' : id, uploadedBy: '林晓', contentType: 'application/pdf', sizeBytes: 1800000 + i * 420000,
      })))
    }
    if (name === 'evidence-extractions') {
      if (supplement && posts >= 4) {
        const results = [{ evidenceId: id, state: 'SUCCEEDED' }, { evidenceId: '4', state: 'FAILED' }]
        if (posts === 5) {
          newReport = true
          results.push({ evidenceId: '5', state: 'SUCCEEDED' })
        }
        return json(results)
      }
      return json([{ evidenceId: id, state: ++extractionReads === 1 ? 'RUNNING' : 'SUCCEEDED' }])
    }
    if (name === 'investigation-runs' && req.method() === 'POST') {
      creationKey = req.headers()['idempotency-key']
      return json({ id: manualId, caseId: items[0].id, createdAt, status: 'QUEUED', evidenceSetVersion: 2 })
    }
    if (name === manualId && url.pathname.includes('/investigation-runs/')) {
      if (++polls <= 2) {
        const reads = polls === 1 ? [] : [{ evidenceId: id, version: 2 }]
        return json({ id: manualId, caseId: items[0].id, createdAt, status: 'RUNNING', evidenceSetVersion: 2,
          progress: { planner: 'MODEL', caseVersion: 2, evidenceSetVersion: 2, evidenceCount: 2, reads } })
      }
      return json({ id: manualId, caseId: items[0].id, createdAt, status: 'FAILED', errorCode: 'TOOL_ERROR', evidenceSetVersion: 2 })
    }
    const runId = url.pathname.split('/').at(-2)
    if (name === 'review' && req.method() === 'PUT') {
      reviewedId = runId
      submission = req.postDataJSON()
      return json({ runId, reportVersion: 1, version: 2, status: submission.decision,
        reviewedBy: '林晓', reviewedAt: createdAt, note: submission.note })
    }
    if (name === 'investigation-runs') {
      const original = { caseId: items[0].id, id, createdAt, status: 'SUCCEEDED', evidenceSetVersion: 2 }
      const runs = [original]
      if (newReport) runs.unshift({ ...original, id: nextId, evidenceSetVersion: 3 })
      return json({ items: runs, hasMore: false })
    }
    if (name === 'report' && runId === nextId) return json({ ...report, runId, trace: {
      planner: 'MODEL', caseVersion: 2, evidenceSetVersion: 3, evidenceCount: 3,
      reads: [{ evidenceId: manualId, version: 1 }, { evidenceId: id, version: 2 }],
    } })
    if (name === 'review' && runId === nextId) return json({ runId, reportVersion: 1, version: 1, status: 'PENDING' })
    if (name === 'report') return json(invalid ? { ...report, claims: [{ ...report.claims[0], style: 'invalid' }] } : report)
    if (name === 'review') return json({ runId: id, reportVersion: 1, version: reviewVersion, status: 'PENDING' })
    return json(items.find(item => item.id === name) || {})
  })
  const button = name => p.getByRole('button', { name, exact: true })
  const shot = async name => {
    await p.mouse.move(0, 0)
    await p.waitForTimeout(150)
    assert.equal(await p.evaluate(() => document.documentElement.scrollWidth), p.viewportSize().width)
    const file = path.join(out, name + '.png')
    await p.evaluate(() => document.fonts.ready)
    const buffer = await p.screenshot({ animations: 'disabled', caret: 'hide' })
    if (update) fs.writeFileSync(file, buffer)
    else {
      const expected = PNG.sync.read(fs.readFileSync(file))
      const actual = PNG.sync.read(buffer)
      if (!expected.data.equals(actual.data)) {
        fs.writeFileSync(file + '.actual.png', buffer)
        throw Error('Visual difference: ' + name)
      }
    }
    console.log(name, update ? 'captured' : 'matched')
  }
  const cdp = await p.context().newCDPSession(p)
  await cdp.send('DOM.enable')
  await cdp.send('CSS.enable')
  await p.addInitScript(() => {
    window.fontShift = 0
    new PerformanceObserver(list => {
      for (const entry of list.getEntries()) if (!entry.hadRecentInput) window.fontShift += entry.value
    }).observe({ type: 'layout-shift', buffered: true })
  })
  await p.goto('http://localhost/', { waitUntil: 'domcontentloaded' })
  await p.locator('.queue li').first().waitFor()
  const metrics = () => p.evaluate(() => ['header', '.toolbar', '.queue li', '#queue-search'].map(selector =>
    document.querySelector(selector).getBoundingClientRect().height))
  await p.waitForTimeout(250)
  const before = await metrics()
  await p.evaluate(() => { window.fontShift = 0 })
  release()
  await p.evaluate(() => document.fonts.ready)
  await p.waitForTimeout(120)
  assert.deepEqual(await metrics(), before)
  assert.equal(before[2], 44)
  const { root } = await cdp.send('DOM.getDocument')
  const hasMisans = fs.existsSync(path.join(__dirname, '..', 'src', 'ui', 'fonts', 'misans', 'misans.css'))
  const fontChecks = [
    ['h1', 'Inter', true],
    ['.queue code', 'JetBrains Mono', true],
  ]
  if (hasMisans) {
    // Check both UI-chrome chars and everyday business chars (外/破/损/申/同/订) to verify zero CJK mixing
    fontChecks.push(['.queue li .truncate', 'MiSans', true])
    fontChecks.push(['.queue li:nth-child(2) .truncate', 'MiSans', true])
    fontChecks.push(['.queue li:nth-child(4) .truncate', 'MiSans', true])
  }
  for (const [selector, expected, strictCustom] of fontChecks) {
    const { nodeId } = await cdp.send('DOM.querySelector', { nodeId: root.nodeId, selector })
    const { fonts } = await cdp.send('CSS.getPlatformFontsForNode', { nodeId })
    console.log(selector, fonts.map(f => [f.familyName, f.isCustomFont, f.glyphCount]))
    assert(fonts.some(f => f.isCustomFont && f.familyName.includes(expected)), `Expected ${expected} on ${selector}`)
    if (strictCustom) {
      assert(fonts.every(f => f.isCustomFont), `Unexpected system fallback font mixed in ${selector}: ${JSON.stringify(fonts)}`)
    }
  }
  console.log('initial', await p.evaluate(() => ({
    shift: window.fontShift, row: document.querySelector('.queue li').offsetHeight,
    fonts: performance.getEntriesByType('resource').filter(r => r.name.includes('.woff2')).map(r => r.encodedBodySize)
  })))
  assert(await p.evaluate(() => window.fontShift < 0.01))
  await button('已关闭').click()
  await p.getByText(items[2].title).waitFor()
  assert.equal(await p.locator('.queue li').count(), 3)
  await button('全部事件').click()
  await p.locator('#queue-search').fill('包裹签收')
  await button('搜索').click()
  await p.getByText(items[1].title).waitFor()
  assert.equal(await p.locator('.queue li').count(), 1)
  await p.locator('#queue-search').fill('')
  await button('搜索').click()
  const first = p.locator('.queue li button').first()
  await first.waitFor()
  await shot('queue')
  await button('创建工单').click()
  await p.locator('#new-case-title').fill('订单 PF-2026 · USB-C 耳机退款 ¥1,299.00')
  await shot('form')
  await p.keyboard.press('Escape')
  await first.click()
  await p.getByText('退件验收单.pdf').waitFor()
  await p.getByText(/正在识别/).waitFor()
  await button('AI 分析').click()
  assert(await button('发起调查').isDisabled())
  await button('证据').click()
  await p.getByText(/已提取文字/).waitFor()
  await shot('evidence')
  await button('活动').click()
  await p.getByText('待审核 → 审核中').waitFor()
  await shot('activity')
  await button('AI 分析').click()
  await p.getByText(report.claims[0].text).waitFor()
  assert.equal(await p.locator('.review-panel').evaluate(el => getComputedStyle(el).lineHeight), '27px')
  if (hasMisans) {
    // Verify Chinese curly quotes (“序列号”) and non-UI business chars in AI report render exclusively with MiSans
    await p.evaluate(() => document.fonts.ready)
    const { root: reportRoot } = await cdp.send('DOM.getDocument')
    const { nodeId: claimNode } = await cdp.send('DOM.querySelector', { nodeId: reportRoot.nodeId, selector: '.review-panel > ul > li' })
    const { fonts: claimFonts } = await cdp.send('CSS.getPlatformFontsForNode', { nodeId: claimNode })
    console.log('.review-panel claim', claimFonts.map(f => [f.familyName, f.isCustomFont, f.glyphCount]))
    assert(claimFonts.some(f => f.isCustomFont && f.familyName.includes('MiSans')))
    assert(claimFonts.every(f => f.isCustomFont), `Unexpected fallback in report claim: ${JSON.stringify(claimFonts)}`)
  }
  await shot('light-report')
  // Desktop 1440px long-text & reading-measure check
  const title = p.locator('.detail h3')
  const originalTitle = await title.innerText()
  const desc = p.locator('.case-description')
  const originalDesc = await desc.innerText()
  await title.evaluate(el => { el.textContent = '订单 PF-2026 · MacBook Pro 14 英寸“退货破损”与售后服务争议 ' + 'A'.repeat(48) })
  await desc.evaluate(el => { el.textContent = (el.textContent + ' 退款金额 ¥1,299.00，核查时间 2026-12-14 09:42，快递签收异常需复核。').repeat(4) })
  await shot('desktop-long')
  await button('切换深色主题').click()
  await shot('analysis')
  const citationButton = button('查看识别文本').first()
  const citationDialog = p.getByRole('dialog', { name: '引文核对' })
  assert.equal(citationReads, 0)
  await citationButton.click()
  await citationDialog.getByText(/识别文本与报告引文不匹配/).waitFor()
  assert.equal(await citationDialog.getByText(/ZX805/).count(), 0)
  await citationDialog.getByRole('button', { name: '重试' }).click()
  await citationDialog.getByText(/ZX805/).waitFor()
  await shot('citation-dark')
  await p.keyboard.press('Escape')
  await citationDialog.waitFor({ state: 'hidden' })
  assert(await citationButton.evaluate(el => el === document.activeElement))
  await title.evaluate((el, value) => { el.textContent = value }, originalTitle)
  await desc.evaluate((el, value) => { el.textContent = value }, originalDesc)
  await p.keyboard.press('Control+k')
  await shot('commands')
  await p.getByRole('combobox', { name: '搜索命令' }).fill('证据')
  await p.keyboard.press('Enter')
  await button('刷新附件').waitFor()
  await p.keyboard.press('Control+b')
  await p.locator('nav[aria-label="事件视图"]').waitFor({ state: 'hidden' })
  await p.keyboard.press('Control+b')
  await p.setViewportSize({ width: 390, height: 844 })
  await p.locator('nav[aria-label="事件视图"]').waitFor({ state: 'hidden' })
  await button('切换浅色主题').click()
  await shot('mobile')
  await title.evaluate(el => { el.textContent = '订单 PF-2026 · MacBook Pro 14 英寸退款与售后服务争议 ' + 'A'.repeat(60) })
  await desc.evaluate(el => { el.textContent = (el.textContent + ' 退款金额 ¥1,299.00，核查时间 2026-12-14 09:42。').repeat(4) })
  await shot('long')
  await title.evaluate((el, value) => { el.textContent = value }, originalTitle)
  await desc.evaluate((el, value) => { el.textContent = value }, originalDesc)
  await button('AI 分析').click()
  await p.getByLabel('复核意见（选填）').fill('已核对原件')
  await p.getByRole('radio', { name: '通过' }).check()
  await shot('mobile-review')
  await citationButton.click()
  await citationDialog.getByText(/ZX805/).waitFor()
  assert(await citationDialog.evaluate(el => el.scrollWidth <= el.clientWidth))
  await shot('citation-mobile')
  await citationDialog.getByRole('button', { name: '关闭' }).click()
  await citationDialog.waitFor({ state: 'hidden' })
  assert.equal(await p.getByLabel('复核意见（选填）').inputValue(), '已核对原件')
  staleCitation = true
  await citationButton.click()
  const reloadReport = p.waitForResponse(response => response.url().endsWith('/report'))
  await button('重新加载报告').click()
  await reloadReport
  await citationDialog.waitFor({ state: 'hidden' })
  staleCitation = false
  await button('证据').click()
  await button('AI 分析').click()
  await button('提交复核').click()
  await p.getByText('已通过', { exact: true }).waitFor()
  assert.deepEqual(submission, { reportVersion: 1, expectedVersion: 1, decision: 'APPROVED', note: '已核对原件' })
  await button('发起调查').click()
  await p.locator('.runs-panel li').getByText('等待运行', { exact: true }).waitFor()
  assert.match(creationKey, /^[a-f0-9-]{36}$/)
  await p.getByText('模型规划 · 已读 0/2 份').waitFor()
  await p.getByText('模型规划 · 已读 1/2 份').waitFor()
  assert.equal(await p.getByText('未引用').count(), 0)
  await p.locator('.runs-panel li').getByText('调查失败', { exact: true }).waitFor({ timeout: 8000 })
  assert.equal(await p.getByText(/调查进度/).count(), 0)
  invalid = true
  await p.locator('.runs-panel li button').last().click()
  await p.getByText(/不符合展示规范/).waitFor()
  invalid = false
  await button('重新加载').click()
  const opinion = p.getByLabel('复核意见（选填）')
  const changes = p.getByRole('radio', { name: '需补充' })
  const runs = p.locator('.runs-panel li button')
  assert.equal(await opinion.inputValue(), '')
  await opinion.fill('请补充开箱视频')
  await changes.check()
  await runs.first().click()
  await runs.last().click()
  assert.equal(await opinion.inputValue(), '请补充开箱视频')
  assert(await changes.isChecked())
  await runs.first().click()
  reviewVersion++
  await runs.last().click()
  assert.equal(await opinion.inputValue(), '')
  assert(await button('提交复核').isDisabled())
  await button('证据').click()
  const picker = p.locator('#case-evidence-file')
  await picker.setInputFiles([{ name: '记录.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-') },
    { name: 'demo.exe', mimeType: '', buffer: Buffer.from('invalid') }])
  await p.evaluate(async () => {
    const data = new DataTransfer()
    const blob = await new Promise(resolve => document.createElement('canvas').toBlob(resolve))
    data.items.add(new File([blob], 'image.png', { type: 'image/png' }))
    document.body.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }))
  })
  await p.getByText(/screenshot-/).first().waitFor()
  await button('活动').click()
  await p.getByText('查看附件').click()
  assert(await button('返回队列').isDisabled())
  await button('上传附件').click()
  await p.waitForSelector('.progress')
  await button('上传附件').waitFor()
  assert.equal(posts, 2)
  await button('重试').first().click()
  await button('上传附件').waitFor()
  assert.equal(posts, 3)
  await button('移除 demo.exe').click()
  await button('返回队列').click()
  assert.equal(await p.evaluate(() => document.activeElement.dataset.case), items[0].id)
  await button('创建工单').click()
  await p.locator('#new-case-title').fill('新售后事件')
  await p.keyboard.press('Escape')
  invalid = false
  supplement = true
  reviewVersion = 1
  await first.click()
  await button('AI 分析').click()
  await p.getByRole('radio', { name: '需补充' }).check()
  await p.getByLabel('复核意见（选填）').fill('请补充签收凭证')
  await button('提交复核').click()
  await button('去补充证据').click()
  assert.equal(reviewedId, id)
  await p.getByText('复核意见：请补充签收凭证').waitFor()
  await picker.setInputFiles({ name: '签收.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-') })
  await button('上传附件').click()
  await p.getByText(/补充附件均未识别成功/).waitFor()
  assert.equal(await button('打开最新调查').count(), 0)
  await picker.setInputFiles({ name: '签收原件.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-') })
  await button('上传附件').click()
  await p.getByText(/1 份可读，其余附件未纳入调查。最新证据集 v3/).waitFor()
  await button('打开最新调查').click()
  await p.locator('summary').filter({ hasText: '调查过程' }).click()
  const steps = p.getByRole('list', { name: '调查步骤' })
  await steps.getByText('用于结论 1、2').waitFor()
  assert.equal(await p.evaluate(() => document.documentElement.scrollWidth), p.viewportSize().width)
  await steps.getByRole('button').last().click()
  await button('刷新附件').waitFor()
  await button('AI 分析').click()
  await p.getByRole('radio', { name: '通过' }).check()
  await button('提交复核').click()
  await p.getByText('已通过', { exact: true }).waitFor()
  assert.equal(reviewedId, nextId)
  assert.deepEqual(errors, [])
  console.log('interactions passed')
}
;(async () => {
  const browser = await chromium.launch({ channel: 'chrome' })
  try { await test(browser) } finally { await browser.close() }
})()
