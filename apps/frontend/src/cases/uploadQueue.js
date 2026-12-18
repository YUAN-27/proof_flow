import { requiresReplacement, uploadFailureMessage } from './evidenceRules.js'

// Rows upload one at a time so a single rejection keeps the attachments already accepted by the
// server. A 401 aborts the queue because every following request would fail the same way.
export async function runUploadQueue(rows, { send, signal, onUploaded }) {
  let count = 0
  for (const row of rows) {
    row.error = ''
    row.progress = 0
    try {
      const created = await send(row, percent => {
        row.progress = percent
      })
      if (signal.aborted) return count
      onUploaded(created, row)
      count++
    } catch (error) {
      if (signal.aborted) return count
      row.replace = requiresReplacement(error.status)
      row.error = uploadFailureMessage(error)
      if (error.status === 401) throw error
    } finally {
      row.progress = null
    }
  }
  return count
}
