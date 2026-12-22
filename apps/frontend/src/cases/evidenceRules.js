export const maxFileBytes = 10 * 1024 * 1024
export const maxDescriptionLength = 500
export const imageTypes = ['image/png', 'image/jpeg', 'image/webp']

export const uploadErrorMessages = {
  400: '文件为空、文件名无效或描述超过 500 字。',
  401: '凭据已失效，请重新登录或检查联调凭据。',
  403: '上传请求被拒绝，请刷新页面后再试。',
  404: '工单或附件不存在，或当前服务尚未启用附件 API。',
  405: '当前服务未启用该附件操作。',
  413: '单个文件不能超过 10 MiB。',
  415: '请选择 PDF、PNG 或 JPEG 文件。',
  503: '当前附件存储空间已满。',
}

export const timeoutUploadMessage = '上传超时，请刷新附件确认后再重试。'
export const unknownUploadMessage = '未确认上传结果，请刷新附件后再重试。'

// The server has the final say, but executables and scripts never belong in an evidence bundle,
// so they are rejected before any byte leaves the browser.
export function validateFile(file) {
  if (/\.(exe|bat|sh|cmd|ps1|com|msi|vbs|js)\s*$/i.test(file.name)) {
    return '禁止上传程序和脚本。暂不支持 ZIP，可改传截图。'
  }
  if (!file.size) return '文件为空，请重新选择。'
  if (file.size > maxFileBytes) return '文件超过 10 MiB，请压缩或换文件。'
  if (!/\.(pdf|png|jpe?g)$/i.test(file.name) ||
      (file.type && !['application/pdf', 'image/png', 'image/jpeg'].includes(file.type))) {
    return '仅支持 PDF、PNG、JPEG，请换文件。'
  }
  return ''
}

// Only these statuses prove the server rejected the file itself, so the operator may pick another.
export function requiresReplacement(status) {
  return [400, 413, 415].includes(status)
}

export function uploadFailureMessage(error) {
  return uploadErrorMessages[error.status] ||
    (error.name === 'TimeoutError' ? timeoutUploadMessage : unknownUploadMessage)
}
