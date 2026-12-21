import { staffCsrf } from './staffApi.js'

const casesUrl = '/api/v1/cases'

export class CaseApiError extends Error {
  constructor(status, code) {
    super(`Case API returned ${status}`)
    this.status = status
    this.code = code
  }
}

async function caseHeaders(credential, method, signal) {
  if (typeof credential === 'string') return { Authorization: `Bearer ${credential}` }
  if (method !== 'GET') {
    const csrf = await staffCsrf(signal)
    return { [csrf.headerName]: csrf.token }
  }
  return {}
}

async function request(path, credential, {
  method = 'GET', body, signal, binary, timeout = 5000, headers: additionalHeaders,
} = {}) {
  if (import.meta.env.DEV && credential?.demo) return credential.demo.request(path, method, body)
  const headers = { ...additionalHeaders, ...await caseHeaders(credential, method, signal) }
  if (body !== undefined && !(body instanceof FormData)) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(body)
  }
  const deadline = AbortSignal.timeout(timeout)
  const response = await fetch(`${casesUrl}${path}`, {
    method,
    headers,
    body,
    signal: signal ? AbortSignal.any([signal, deadline]) : deadline,
  })
  if (!response.ok) {
    if (typeof credential !== 'string' && response.status === 401) credential.expired()
    const problem = await response.json().catch(() => null)
    throw new CaseApiError(response.status, problem?.code)
  }
  return binary ? response.blob() : response.json()
}

export { request as requestCaseApi }

export function createCase(token, title, description) {
  return request('', token, { method: 'POST', body: { title, description } })
}

export function readCase(token, id) {
  return request(`/${encodeURIComponent(id)}`, token)
}

export function listCases(credential, { status, query, limit, offset, signal, archived = false }) {
  const params = new URLSearchParams({ q: query, offset })
  if (limit !== undefined) params.set('limit', limit)
  if (status) params.set('status', status)
  if (archived) params.set('archived', 'true')
  return request(`?${params}`, credential, { signal })
}

export function readCaseAudit(credential, id, signal) {
  return request(`/${encodeURIComponent(id)}/audit`, credential, { signal })
}

export function updateCaseStatus(token, id, expectedVersion, status) {
  return request(`/${encodeURIComponent(id)}/status`, token, {
    method: 'PATCH', body: { expectedVersion, status },
  })
}

export function setCaseArchived(token, id, expectedVersion, archived) {
  return request(`/${encodeURIComponent(id)}/archive`, token, {
    method: 'PATCH', body: { expectedVersion, archived },
  })
}

function evidencePath(caseId) {
  return `/${encodeURIComponent(caseId)}/evidence`
}

export function listExtractions(credential, caseId, signal) {
  return request(`/${encodeURIComponent(caseId)}/evidence-extractions`, credential, { signal })
}

export function readLatestExtraction(credential, caseId, evidenceId, signal) {
  return request(`${evidencePath(caseId)}/${encodeURIComponent(evidenceId)}/extraction`, credential, { signal })
}

export function listEvidence(token, caseId, signal) {
  return request(evidencePath(caseId), token, { signal })
}

export async function uploadEvidence(credential, caseId, file, signal, onProgress, description = '') {
  const trimmed = typeof description === 'string' ? description.trim() : ''
  if (import.meta.env.DEV && credential?.demo) return credential.demo.upload(caseId, file, trimmed)
  const body = new FormData()
  body.append('file', file)
  if (trimmed) body.append('description', trimmed)
  try {
    const headers = await caseHeaders(credential, 'POST', signal)
    signal?.throwIfAborted()

    return await new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest()
      const abort = () => xhr.abort()
      xhr.open('POST', casesUrl + evidencePath(caseId))
      xhr.responseType = 'json'
      xhr.timeout = 60000
      for (const [name, value] of Object.entries(headers)) xhr.setRequestHeader(name, value)

      xhr.upload.addEventListener('progress', (event) => {
        if (event.lengthComputable && event.total > 0) {
          onProgress?.(Math.floor(100 * event.loaded / event.total))
        }
      })
      xhr.upload.addEventListener('load', () => onProgress?.(100))
      xhr.addEventListener('load', () => {
        if (xhr.status < 200 || xhr.status >= 300) {
          reject(new CaseApiError(xhr.status, xhr.response?.code))
        } else if (!xhr.response?.id) {
          reject(new Error('Invalid evidence upload response'))
        } else {
          resolve(xhr.response)
        }
      })
      xhr.addEventListener('error', () => reject(new TypeError('Evidence upload network error')))
      xhr.addEventListener('timeout', () => reject(new DOMException('Evidence upload timed out', 'TimeoutError')))
      xhr.addEventListener('abort', () => reject(signal?.reason ?? new DOMException('Upload aborted', 'AbortError')))
      xhr.addEventListener('loadend', () => signal?.removeEventListener('abort', abort))
      xhr.send(body)
      signal?.addEventListener('abort', abort, { once: true })
    })
  } catch (error) {
    if (typeof credential !== 'string' && error.status === 401) credential.expired()
    throw error
  }
}

export function downloadEvidence(token, caseId, evidenceId, signal) {
  return request(`${evidencePath(caseId)}/${encodeURIComponent(evidenceId)}`, token, {
    signal, binary: true, timeout: 60000,
  })
}
