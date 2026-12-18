import { investigationErrorMessage } from './investigationApi.js'

export const uncertainCreationMessage = '未能确认创建结果。重试会沿用本次请求，避免重复创建。'

export function nextAttemptKey(current) {
  return current ?? crypto.randomUUID()
}

// Only a 4xx proves the run was never queued. 5xx, timeouts and transport failures leave the
// outcome unknown, so the same key must be replayed and the server deduplicates it.
export function creationAttemptFailure(cause) {
  if (cause?.status >= 400 && cause?.status < 500) {
    return { retainKey: false, message: investigationErrorMessage(cause) }
  }
  return { retainKey: true, message: uncertainCreationMessage }
}
