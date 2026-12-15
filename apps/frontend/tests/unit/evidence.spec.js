import { describe, expect, it, vi } from 'vitest'
import { CaseApiError } from '../../src/cases/caseApi.js'
import { maxFileBytes, requiresReplacement, validateFile } from '../../src/cases/evidenceRules.js'
import { runUploadQueue } from '../../src/cases/uploadQueue.js'

const file = (name, size = 2048, type = '') => ({ name, size, type })
const scriptMessage = '禁止上传程序和脚本。暂不支持 ZIP，可改传截图。'
const typeMessage = '仅支持 PDF、PNG、JPEG，请换文件。'
const row = name => ({ file: { name }, error: '', progress: null })
const liveSignal = () => new AbortController().signal
const collect = () => {
  const uploaded = []
  return { uploaded, onUploaded: created => uploaded.push(created.id) }
}

describe('附件校验', () => {
  it('接受契约支持的 PDF、PNG 与 JPEG', () => {
    expect(validateFile(file('退货单.pdf', 1024, 'application/pdf'))).toBe('')
    expect(validateFile(file('A.PNG', 1024, 'image/png'))).toBe('')
    expect(validateFile(file('photo.JPEG', 1024))).toBe('')
    expect(validateFile(file('boundary.png', maxFileBytes, 'image/png'))).toBe('')
  })

  it.each([
    ['可执行文件', file('invoice.exe', 4096), scriptMessage],
    ['大写并带尾随空格的脚本名', file('Report.JS ', 4096, 'image/png'), scriptMessage],
    ['伪装成图片的脚本', file('shell.png.exe', 4096, 'image/png'), scriptMessage],
    ['压缩包', file('photos.zip', 4096, 'application/zip'), typeMessage],
    ['空文件', file('empty.png', 0, 'image/png'), '文件为空，请重新选择。'],
    ['超过 10 MiB', file('big.png', maxFileBytes + 1, 'image/png'), '文件超过 10 MiB，请压缩或换文件。'],
    ['没有扩展名', file('screenshot', 1024, 'image/png'), typeMessage],
    ['不支持的图片格式', file('shot.webp', 1024, 'image/webp'), typeMessage],
    ['声明类型与扩展名不符', file('payload.png', 1024, 'text/html'), typeMessage],
    ['图片扩展名下塞入脚本类型', file('evil.png', 1024, 'application/x-php'), typeMessage],
  ])('拒绝%s', (_label, candidate, message) => {
    expect(validateFile(candidate)).toBe(message)
  })

  it('脚本与可执行判定优先于大小和类型', () => {
    expect(validateFile(file('malicious.exe', maxFileBytes + 1, 'image/png'))).toBe(scriptMessage)
    expect(validateFile(file('tiny.exe', 0))).toBe(scriptMessage)
  })

  it('仅在服务端确认拒绝文件本身时要求换文件', () => {
    expect([400, 413, 415].every(requiresReplacement)).toBe(true)
    expect([401, 403, 503, undefined].some(requiresReplacement)).toBe(false)
  })
})

describe('附件队列上传', () => {
  it('逐个上传并回报累计数量', async () => {
    const rows = [file('a.png'), file('b.png')].map(candidate => row(candidate.name))
    const { uploaded, onUploaded } = collect()
    const send = vi.fn(async candidate => ({ id: candidate.file.name }))

    const count = await runUploadQueue(rows, { send, signal: liveSignal(), onUploaded })

    expect(count).toBe(2)
    expect(uploaded).toEqual(['a.png', 'b.png'])
    expect(rows.every(item => item.error === '' && item.progress === null)).toBe(true)
  })

  it('部分失败时保留已成功附件，并继续处理后续条目', async () => {
    const rows = ['a.png', 'b.png', 'c.png'].map(row)
    const { uploaded, onUploaded } = collect()
    const send = vi.fn(async candidate => {
      if (candidate.file.name === 'b.png') throw new CaseApiError(413)
      return { id: candidate.file.name }
    })

    const count = await runUploadQueue(rows, { send, signal: liveSignal(), onUploaded })

    expect(send).toHaveBeenCalledTimes(3)
    expect(count).toBe(2)
    expect(uploaded).toEqual(['a.png', 'c.png'])
    expect(rows[1].error).toBe('单个文件不能超过 10 MiB。')
    expect(rows[1].replace).toBe(true)
  })

  it('凭据失效时中断队列，此前接受的附件仍然保留', async () => {
    const rows = ['a.png', 'b.png', 'c.png'].map(row)
    const { uploaded, onUploaded } = collect()
    const send = vi.fn(async candidate => {
      if (candidate.file.name === 'b.png') throw new CaseApiError(401)
      return { id: candidate.file.name }
    })

    await expect(runUploadQueue(rows, { send, signal: liveSignal(), onUploaded }))
      .rejects.toBeInstanceOf(CaseApiError)

    expect(uploaded).toEqual(['a.png'])
    expect(send).toHaveBeenCalledTimes(2)
    expect(rows[1].error).toBe('凭据已失效，请重新登录或检查联调凭据。')
    expect(rows[1].replace).toBe(false)
  })

  it.each([
    ['服务空间已满', new CaseApiError(503, 'STORAGE_UNAVAILABLE'), '当前附件存储空间已满。', false],
    ['格式不被接受', new CaseApiError(415), '请选择 PDF、PNG 或 JPEG 文件。', true],
    ['上传超时', new DOMException('timeout', 'TimeoutError'), '上传超时，请刷新附件确认后再重试。', false],
    ['结果未知', new TypeError('fetch failed'), '未确认上传结果，请刷新附件后再重试。', false],
  ])('失败条目独立标记：%s', async (_label, error, message, replace) => {
    const rows = ['only.png'].map(row)
    const { onUploaded } = collect()
    const send = vi.fn(async () => {
      throw error
    })

    const count = await runUploadQueue(rows, { send, signal: liveSignal(), onUploaded })

    expect(count).toBe(0)
    expect(rows[0]).toMatchObject({ error: message, replace, progress: null })
  })

  it('上报上传进度并在结束后复位', async () => {
    const rows = ['a.png'].map(row)
    const seen = []
    const { onUploaded } = collect()

    await runUploadQueue(rows, {
      signal: liveSignal(),
      onUploaded,
      send: async (candidate, onProgress) => {
        onProgress(37)
        seen.push(candidate.progress)
        onProgress(100)
        seen.push(candidate.progress)
        return { id: 'evidence-1' }
      },
    })

    expect(seen).toEqual([37, 100])
    expect(rows[0].progress).toBeNull()
  })

  it('切换工单中断后不再发送剩余请求', async () => {
    const controller = new AbortController()
    const rows = ['a.png', 'b.png'].map(row)
    const { uploaded, onUploaded } = collect()
    const send = vi.fn(async candidate => {
      controller.abort(new DOMException('unmounted', 'AbortError'))
      return { id: candidate.file.name }
    })

    const count = await runUploadQueue(rows, { send, signal: controller.signal, onUploaded })

    expect(send).toHaveBeenCalledTimes(1)
    expect(count).toBe(0)
    expect(uploaded).toEqual([])
  })
})
