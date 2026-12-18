import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { startExtractionPolling } from '../../src/cases/extractionPoll.js'
import { CaseApiError } from '../../src/cases/caseApi.js'
import { evidenceId, otherEvidenceId } from './fixtures.js'

function deferred() {
  let resolve
  const promise = new Promise(res => {
    resolve = res
  })
  return { promise, resolve }
}

function withPolling(read, extra = {}) {
  const controller = new AbortController()
  const onUpdate = vi.fn()
  const onUnavailable = vi.fn()
  startExtractionPolling({
    read, signal: controller.signal, onUpdate, onUnavailable, ...extra,
  })
  return { controller, onUpdate, onUnavailable }
}

const settled = [{ evidenceId, state: 'SUCCEEDED' }]

beforeEach(() => vi.useFakeTimers())
afterEach(() => vi.useRealTimers())

describe('OCR 识别进度轮询', () => {
  it('等待识别时按固定间隔继续轮询，完成后停止', async () => {
    const read = vi.fn()
      .mockResolvedValueOnce([{ evidenceId, state: 'QUEUED' }])
      .mockResolvedValueOnce([{ evidenceId, state: 'RUNNING' }])
      .mockResolvedValueOnce(settled)
    const { onUpdate } = withPolling(read)
    await vi.advanceTimersByTimeAsync(0)
    expect(onUpdate).toHaveBeenCalledWith([{ evidenceId, state: 'QUEUED' }])

    await vi.advanceTimersByTimeAsync(2999)
    expect(read).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(read).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(3000)
    expect(read).toHaveBeenCalledTimes(3)

    await vi.advanceTimersByTimeAsync(60000)
    expect(read).toHaveBeenCalledTimes(3)
  })

  it('识别失败同样停止轮询', async () => {
    const read = vi.fn().mockResolvedValue([{ evidenceId, state: 'FAILED' }])
    withPolling(read)
    await vi.advanceTimersByTimeAsync(60000)
    expect(read).toHaveBeenCalledTimes(1)
  })

  it('只要还有一份附件在处理就继续轮询', async () => {
    const read = vi.fn()
      .mockResolvedValue([{ evidenceId, state: 'SUCCEEDED' }, { evidenceId: otherEvidenceId, state: 'RUNNING' }])
    withPolling(read)
    await vi.advanceTimersByTimeAsync(9000)
    expect(read).toHaveBeenCalledTimes(4)
  })

  it('切换工单后停止后续请求', async () => {
    const read = vi.fn().mockResolvedValue([{ evidenceId, state: 'QUEUED' }])
    const { controller } = withPolling(read)
    await vi.advanceTimersByTimeAsync(3000)
    expect(read).toHaveBeenCalledTimes(2)

    controller.abort()
    await vi.advanceTimersByTimeAsync(60000)
    expect(read).toHaveBeenCalledTimes(2)
  })

  it('在途请求返回时若已切换工单，旧结果不覆盖新进度', async () => {
    const stale = deferred()
    const controller = new AbortController()
    const onUpdate = vi.fn()
    startExtractionPolling({
      read: () => stale.promise, signal: controller.signal, onUpdate, onUnavailable: vi.fn(),
    })
    await vi.advanceTimersByTimeAsync(0)
    expect(onUpdate).not.toHaveBeenCalled()

    controller.abort()
    stale.resolve(settled)
    await vi.advanceTimersByTimeAsync(60000)
    expect(onUpdate).not.toHaveBeenCalled()
  })

  it('读取被中断时既不更新进度也不报错', async () => {
    const controller = new AbortController()
    const onUpdate = vi.fn()
    const onUnavailable = vi.fn()
    startExtractionPolling({
      signal: controller.signal,
      onUpdate,
      onUnavailable,
      read: () => new Promise((_resolve, reject) => {
        controller.signal.addEventListener('abort', () => reject(controller.signal.reason), { once: true })
      }),
    })
    await vi.advanceTimersByTimeAsync(0)
    controller.abort(new DOMException('switched', 'AbortError'))
    await vi.advanceTimersByTimeAsync(60000)
    expect(onUpdate).not.toHaveBeenCalled()
    expect(onUnavailable).not.toHaveBeenCalled()
  })

  it.each([
    ['接口未启用', new CaseApiError(404), false],
    ['操作不支持', new CaseApiError(405), false],
    ['服务不可用', new CaseApiError(503, 'STORAGE_UNAVAILABLE'), true],
    ['连接中断', new TypeError('fetch failed'), true],
  ])('读取失败：%s 时清空进度并决定是否提示', async (_label, cause, expectUnavailable) => {
    const read = vi.fn().mockRejectedValue(cause)
    const { onUpdate, onUnavailable } = withPolling(read)
    await vi.advanceTimersByTimeAsync(30000)
    expect(onUpdate).toHaveBeenCalledWith([])
    expect(onUnavailable).toHaveBeenCalledTimes(expectUnavailable ? 1 : 0)
    expect(read).toHaveBeenCalledTimes(1)
  })

  it('支持自定义轮询间隔', async () => {
    const read = vi.fn().mockResolvedValue([{ evidenceId, state: 'QUEUED' }])
    withPolling(read, { delay: 500 })
    await vi.advanceTimersByTimeAsync(500)
    expect(read).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1000)
    expect(read).toHaveBeenCalledTimes(4)
  })
})
