import { afterEach, describe, expect, it, vi } from 'vitest'
import { createInvestigationRun } from '../../src/runs/investigationApi.js'
import { CaseApiError } from '../../src/cases/caseApi.js'
import {
  creationAttemptFailure, nextAttemptKey, uncertainCreationMessage,
} from '../../src/runs/idempotency.js'
import { caseId, makeRun, uuidPattern } from './fixtures.js'

afterEach(() => vi.unstubAllGlobals())

function stubFetch(response) {
  const calls = []
  vi.stubGlobal('fetch', async (url, options) => {
    calls.push({ url, options })
    return response(url, options)
  })
  return calls
}

const accepted = () => ({ ok: true, status: 202, json: async () => makeRun() })

describe('调查发起的幂等性', () => {
  it('首次发起生成符合契约 UUID 形式的幂等键', () => {
    expect(nextAttemptKey(null)).toMatch(uuidPattern)
    expect(nextAttemptKey(null)).not.toBe(nextAttemptKey(null))
  })

  it('重试沿用同一个键而不是新生成', () => {
    const retained = nextAttemptKey(null)
    expect(nextAttemptKey(retained)).toBe(retained)
  })

  it('把幂等键与工单编号一起发给调查接口', async () => {
    const calls = stubFetch(accepted)
    await createInvestigationRun('token', 'case 1', 'key-1', undefined)
    const [call] = calls
    expect(call.options.method).toBe('POST')
    expect(call.options.headers['Idempotency-Key']).toBe('key-1')
    expect(call.options.headers.Authorization).toBe('Bearer token')
    expect(call.url).toBe('/api/v1/cases/case%201/investigation-runs')
  })

  it('沿用键重发时两次请求携带相同的幂等键', async () => {
    const calls = stubFetch(accepted)
    const key = nextAttemptKey(null)
    await createInvestigationRun('token', caseId, key, undefined)
    await createInvestigationRun('token', caseId, nextAttemptKey(key), undefined)
    expect(calls).toHaveLength(2)
    expect(calls[1].options.headers['Idempotency-Key']).toBe(calls[0].options.headers['Idempotency-Key'])
  })

  it('服务端明确拒绝后允许换新键重试', () => {
    for (const cause of [
      new CaseApiError(400, 'INVALID_REQUEST'),
      new CaseApiError(401),
      new CaseApiError(403),
      new CaseApiError(404, 'CASE_NOT_FOUND'),
    ]) {
      const failure = creationAttemptFailure(cause)
      expect(failure.retainKey).toBe(false)
      expect(failure.message).not.toBe(uncertainCreationMessage)
    }
    expect(creationAttemptFailure(new CaseApiError(403)).message).toBe('当前会话无法执行此操作。')
  })

  it.each([
    ['服务不可用', new CaseApiError(503, 'STORAGE_UNAVAILABLE')],
    ['请求超时', new DOMException('timeout', 'TimeoutError')],
    ['连接中断', new TypeError('fetch failed')],
    ['响应结构不合规', new Error('Invalid investigation run')],
  ])('%s：结果未知时保留同一个键', (_label, cause) => {
    const failure = creationAttemptFailure(cause)
    expect(failure.retainKey).toBe(true)
    expect(failure.message).toBe(uncertainCreationMessage)
  })

  it('切换到其他工单时中断在途请求', async () => {
    const calls = stubFetch((_url, options) => new Promise((_resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(options.signal.reason), { once: true })
    }))
    const controller = new AbortController()
    const pending = createInvestigationRun('token', caseId, 'key-1', controller.signal)
    await new Promise(setImmediate)
    expect(calls[0].options.signal.aborted).toBe(false)
    controller.abort(new DOMException('switched', 'AbortError'))
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' })
  })

  it('冲突响应抛出带状态与业务码的错误供上层判断', async () => {
    stubFetch(async () => ({
      ok: false, status: 409, json: async () => ({ code: 'EXTRACTION_PENDING' }),
    }))
    const error = await createInvestigationRun('token', caseId, 'key-1', undefined).catch(cause => cause)
    expect(error).toBeInstanceOf(CaseApiError)
    expect(creationAttemptFailure(error)).toEqual({
      retainKey: false, message: '附件识别尚未完成，完成后会自动启动调查。',
    })
  })
})
