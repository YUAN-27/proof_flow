// Dev-only, per-tab data. No request or file leaves this workspace.
export function createDemo() {
  const cases = []
  const histories = new Map()
  const attachments = new Map()
  const actorId = '演示客服'
  const now = () => new Date().toISOString()

  function create({ title, description }) {
    const id = crypto.randomUUID()
    const item = { id, title, description, version: 1, status: 'OPEN' }
    cases.unshift(item)
    histories.set(id, [{ operation: 'CREATED', version: 1, occurredAt: now(), actorId }])
    attachments.set(id, [])
    return item
  }

  function advance(item, status) {
    histories.get(item.id).push({
      previousStatus: item.status, status, actorId, occurredAt: now(), version: ++item.version,
    })
    item.status = status
    return item
  }

  const done = create({ title: '退款金额核对', description: '已核对优惠券抵扣记录。' })
  advance(done, 'IN_REVIEW')
  advance(done, 'CLOSED')
  advance(create({ title: '物流延误导致退款争议', description: '核对承诺送达时间和实际签收时间。' }), 'IN_REVIEW')
  create({ title: '包裹签收后发现配件缺失', description: '买家反馈包装内缺少充电线，请核对装箱清单。' })
  const sample = create({ title: '退货商品序列号与发货记录不符', description: '仓库发现序列号不一致，请核对发货照片与退货开箱记录。' })
  const runId = crypto.randomUUID()
  const createdAt = now()

  function request(path, method, body) {
    const [route, search] = path.split('?')
    const [, id, resource, run, section] = route.split('/')
    if (!id) {
      if (method === 'POST') return { ...create(body) }
      const params = new URLSearchParams(search)
      const status = params.get('status')
      const query = params.get('q') || ''
      const offset = Number(params.get('offset'))
      const end = offset + Number(params.get('limit'))
      const list = cases.filter(item => (!status || item.status === status)
        && (item.title.includes(query) || item.id.includes(query)))
      return { items: structuredClone(list.slice(offset, end)), hasMore: list.length > end }
    }
    const item = cases.find(row => row.id === id)
    if (!item) throw new Error('Unknown sample case')
    if (!resource) return { ...item }
    if (resource === 'status') return { ...advance(item, body.status) }
    if (resource === 'audit') return structuredClone(histories.get(id))
    if (resource === 'evidence-extractions') return []
    if (resource === 'evidence') {
      const files = attachments.get(id)
      return run ? files.find(entry => entry.meta.id === run).file : files.map(entry => entry.meta)
    }
    if (resource === 'investigation-runs') {
      if (!run) return { items: id === sample.id ? [
        { id: runId, caseId: id, createdAt, status: 'SUCCEEDED', evidenceSetVersion: 0 },
      ] : [], hasMore: false }
      if (section === 'report') return {
        runId, version: 1, claims: [],
        gaps: [{ id: 'photo', description: '调查时缺少出库和退货验收照片，无法核对序列号。' }],
        actions: [{ type: 'request_evidence', gapId: 'photo', description: '请仓库补充能看清序列号的两张照片。' }],
      }
      if (section === 'review') return { runId, reportVersion: 1, version: 1, status: 'PENDING' }
    }
    throw new Error('Unsupported demo action')
  }

  function upload(id, file, description = '') {
    const meta = {
      id: crypto.randomUUID(), filename: file.name, contentType: file.type,
      sizeBytes: file.size, uploadedBy: actorId, description: description.trim(),
    }
    attachments.get(id).push({ meta, file })
    return meta
  }
  return { request, upload }
}
