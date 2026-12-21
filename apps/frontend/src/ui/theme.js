import { ref } from 'vue'

const key = 'proof-flow.theme'
const DURATION = 520
const EASING = 'cubic-bezier(0.22, 1, 0.36, 1)'
const SWITCHING_CLASS = 'theme-switching'
const OVERLAY_CLASS = 'theme-reveal-overlay'
const VIEWPORT_CLASS = 'theme-reveal-viewport'

const system = window.matchMedia('(prefers-color-scheme: dark)')
const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)')

let lastPointerPoint = null
let activeTransition = null
let activeOverlay = null
let activeFallbackAnim = null

function initial() {
  try {
    const value = localStorage.getItem(key)
    if (['dark', 'light'].includes(value)) return value
  } catch { /* Storage may be unavailable. */ }
  return system.matches ? 'dark' : 'light'
}

export const theme = ref(initial())
document.documentElement.dataset.theme = theme.value

function saveTheme(next) {
  try {
    localStorage.setItem(key, next)
  } catch { /* Keep the in-memory choice. */ }
}

function applyTheme(next) {
  theme.value = next
  document.documentElement.dataset.theme = next
  saveTheme(next)
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max)
}

export function getRevealRadius(x, y, width = window.innerWidth, height = window.innerHeight) {
  return Math.hypot(Math.max(x, width - x), Math.max(y, height - y))
}

export function recordThemePointer(event) {
  const touch = event?.touches?.[0] || event?.changedTouches?.[0]
  const source = touch || event
  if (typeof source?.clientX === 'number' && typeof source?.clientY === 'number') {
    lastPointerPoint = { x: source.clientX, y: source.clientY }
  }
}

function rectCenter(el) {
  if (!el || typeof el.getBoundingClientRect !== 'function') return null
  const rect = el.getBoundingClientRect()
  if (rect.width === 0 && rect.height === 0) return null
  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 }
}

function getOrigin(event) {
  const width = window.innerWidth
  const height = window.innerHeight

  if (event?.detail === 0) {
    const center = rectCenter(event.currentTarget)
      || rectCenter(document.activeElement !== document.body ? document.activeElement : null)
      || { x: width / 2, y: height / 2 }
    return { x: clamp(center.x, 0, width), y: clamp(center.y, 0, height) }
  }

  const hasCoords = typeof event?.clientX === 'number'
    && typeof event?.clientY === 'number'
    && (event.clientX !== 0 || event.clientY !== 0)
  const raw = hasCoords
    ? { x: event.clientX, y: event.clientY }
    : lastPointerPoint
      || rectCenter(event?.currentTarget)
      || rectCenter(document.activeElement !== document.body ? document.activeElement : null)
      || { x: width / 2, y: height / 2 }

  return { x: clamp(raw.x, 0, width), y: clamp(raw.y, 0, height) }
}

function cleanupTransition() {
  if (activeTransition) {
    try { activeTransition.skipTransition?.() } catch { /* Already finished. */ }
    activeTransition = null
  }
  if (activeFallbackAnim) {
    try { activeFallbackAnim.cancel?.() } catch { /* Already finished. */ }
    activeFallbackAnim = null
  }
  if (activeOverlay) {
    activeOverlay.remove()
    activeOverlay = null
  }
  document.documentElement.classList.remove(SWITCHING_CLASS)
}

function switchWithViewTransition(next, x, y, endRadius) {
  const root = document.documentElement
  const clipPath = [
    `circle(0px at ${x}px ${y}px)`,
    `circle(${endRadius}px at ${x}px ${y}px)`,
  ]

  root.classList.add(SWITCHING_CLASS)
  const transition = document.startViewTransition(() => applyTheme(next))
  activeTransition = transition

  transition.ready
    .then(() => {
      if (activeTransition !== transition) return
      root.animate(
        { clipPath },
        {
          duration: DURATION,
          easing: EASING,
          pseudoElement: '::view-transition-new(root)',
        },
      )
    })
    .catch(() => { /* Transition skipped or aborted. */ })

  transition.finished.finally(() => {
    if (activeTransition === transition) {
      activeTransition = null
      root.classList.remove(SWITCHING_CLASS)
    }
  })
}

function switchWithFallback(next, x, y, endRadius) {
  const root = document.documentElement
  const source = document.getElementById('app') || document.body
  const startClip = `circle(0px at ${x}px ${y}px)`
  const endClip = `circle(${endRadius}px at ${x}px ${y}px)`

  const overlay = document.createElement('div')
  overlay.className = OVERLAY_CLASS
  overlay.dataset.theme = next
  overlay.setAttribute('aria-hidden', 'true')
  overlay.style.clipPath = startClip

  if (typeof overlay.animate !== 'function') {
    applyTheme(next)
    return
  }

  const viewport = document.createElement('div')
  viewport.className = VIEWPORT_CLASS
  viewport.style.top = `${-window.scrollY}px`
  viewport.style.left = `${-window.scrollX}px`

  const clone = source.cloneNode(true)
  clone.removeAttribute('id')
  clone.querySelectorAll('[id]').forEach(el => el.removeAttribute('id'))
  clone.querySelectorAll('script').forEach(el => el.remove())

  viewport.appendChild(clone)
  overlay.appendChild(viewport)
  document.body.appendChild(overlay)
  activeOverlay = overlay

  const anim = overlay.animate(
    { clipPath: [startClip, endClip] },
    { duration: DURATION, easing: EASING, fill: 'forwards' },
  )
  activeFallbackAnim = anim

  anim.finished
    .then(() => {
      if (activeOverlay !== overlay) return
      root.classList.add(SWITCHING_CLASS)
      applyTheme(next)
      const finish = () => {
        if (activeOverlay === overlay) {
          overlay.remove()
          activeOverlay = null
          activeFallbackAnim = null
        }
        root.classList.remove(SWITCHING_CLASS)
      }
      if (typeof requestAnimationFrame === 'function') requestAnimationFrame(finish)
      else finish()
    })
    .catch(() => { /* Canceled by a subsequent click. */ })
}

export function toggleTheme(event) {
  const next = theme.value === 'light' ? 'dark' : 'light'
  const { x, y } = getOrigin(event)
  lastPointerPoint = null

  if (reducedMotion.matches) {
    cleanupTransition()
    applyTheme(next)
    return
  }

  cleanupTransition()
  const endRadius = getRevealRadius(x, y)

  if (typeof document.startViewTransition === 'function') {
    switchWithViewTransition(next, x, y, endRadius)
  } else {
    switchWithFallback(next, x, y, endRadius)
  }
}
