// OCR progress keeps polling while any attachment is still queued or being read.
const activeStates = ['QUEUED', 'RUNNING']

export const extractionPollDelay = 3000

export function hasActiveExtractions(results) {
  return results.some(item => activeStates.includes(item.state))
}

// A deployment without the extraction endpoint answers 404/405; that is an absent feature, not a
// failed read, so it must not be reported as a progress error.
export function isExtractionReadUnsupported(cause) {
  return [404, 405].includes(cause?.status)
}

export function startExtractionPolling({
  read, signal, onUpdate, onUnavailable, delay = extractionPollDelay,
}) {
  let timer = null
  const stop = () => {
    if (timer !== null) clearTimeout(timer)
    timer = null
  }
  signal.addEventListener('abort', stop, { once: true })

  async function poll() {
    try {
      const results = await read(signal)
      // Never publish a response that belongs to a superseded case or an unmounted panel.
      if (signal.aborted) return
      onUpdate(results)
      if (hasActiveExtractions(results)) timer = setTimeout(poll, delay)
    } catch (cause) {
      if (signal.aborted) return
      onUpdate([])
      if (!isExtractionReadUnsupported(cause)) onUnavailable()
    }
  }

  poll()
  return stop
}
