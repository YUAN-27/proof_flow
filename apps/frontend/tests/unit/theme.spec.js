import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

function setupDom({ reduced = false, hasViewTransition = true } = {}) {
  const classes = new Set()
  const storage = new Map()
  const appended = []
  const rootAnimate = vi.fn()
  const overlayAnimate = vi.fn()
  const finishCallbacks = []

  const root = {
    dataset: {},
    classList: {
      add: name => classes.add(name),
      remove: name => classes.delete(name),
      contains: name => classes.has(name),
    },
    animate: rootAnimate,
  }

  function makeElement(tag) {
    const attrs = new Map()
    const el = {
      tagName: tag.toUpperCase(),
      className: '',
      dataset: {},
      style: {},
      children: [],
      setAttribute: (k, v) => attrs.set(k, v),
      getAttribute: k => attrs.get(k),
      removeAttribute: k => attrs.delete(k),
      appendChild(child) {
        this.children.push(child)
        return child
      },
      querySelectorAll: () => [],
      remove() {
        const idx = appended.indexOf(this)
        if (idx >= 0) appended.splice(idx, 1)
      },
      cloneNode() {
        return makeElement('div')
      },
      animate: overlayAnimate,
    }
    return el
  }

  const appEl = makeElement('div')
  const body = {
    appendChild(child) {
      appended.push(child)
      return child
    },
  }

  const doc = {
    documentElement: root,
    body,
    activeElement: body,
    getElementById: id => (id === 'app' ? appEl : null),
    createElement: tag => makeElement(tag),
  }

  if (hasViewTransition) {
    doc.startViewTransition = vi.fn(cb => {
      cb()
      const ready = Promise.resolve()
      const finished = new Promise(resolve => {
        finishCallbacks.push(resolve)
      })
      return {
        ready,
        finished,
        skipTransition: vi.fn(),
      }
    })
  }

  vi.stubGlobal('document', doc)
  vi.stubGlobal('localStorage', {
    getItem: k => storage.get(k) ?? null,
    setItem: (k, v) => storage.set(k, v),
  })
  vi.stubGlobal('requestAnimationFrame', cb => cb())
  vi.stubGlobal('window', {
    innerWidth: 1000,
    innerHeight: 800,
    scrollX: 0,
    scrollY: 120,
    matchMedia: query => ({
      matches: query.includes('prefers-reduced-motion') ? reduced : false,
    }),
  })

  return { root, storage, appended, rootAnimate, overlayAnimate, finishCallbacks, doc }
}

describe('theme 圆形扩散切换', () => {
  beforeEach(() => {
    vi.resetModules()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('精确计算点击坐标到视口最远角的半径', async () => {
    setupDom()
    const { getRevealRadius } = await import('../../src/ui/theme.js')
    expect(getRevealRadius(0, 0, 300, 400)).toBe(500)
    expect(getRevealRadius(200, 300, 300, 400)).toBeCloseTo(Math.hypot(200, 300))
  })

  it('优先使用 View Transitions API 并从点击坐标向外扩散，结束后清理临时类', async () => {
    const env = setupDom({ hasViewTransition: true })
    const { theme, toggleTheme } = await import('../../src/ui/theme.js')
    expect(theme.value).toBe('light')

    toggleTheme({ clientX: 900, clientY: 20, detail: 1 })
    expect(env.doc.startViewTransition).toHaveBeenCalledTimes(1)
    expect(theme.value).toBe('dark')
    expect(env.root.dataset.theme).toBe('dark')
    expect(env.storage.get('proof-flow.theme')).toBe('dark')
    expect(env.root.classList.contains('theme-switching')).toBe(true)

    await Promise.resolve()
    const expectedRadius = Math.hypot(900, 780)
    expect(env.rootAnimate).toHaveBeenCalledWith(
      {
        clipPath: [
          'circle(0px at 900px 20px)',
          `circle(${expectedRadius}px at 900px 20px)`,
        ],
      },
      expect.objectContaining({
        pseudoElement: '::view-transition-new(root)',
        duration: 520,
      }),
    )

    env.finishCallbacks.shift()()
    await Promise.resolve()
    expect(env.root.classList.contains('theme-switching')).toBe(false)
  })

  it('不支持 View Transitions API 时使用新主题覆盖层降级并在结束后移除', async () => {
    const env = setupDom({ hasViewTransition: false })
    let finishAnim
    env.overlayAnimate.mockReturnValue({
      finished: new Promise(resolve => { finishAnim = resolve }),
      cancel: vi.fn(),
    })

    const { theme, toggleTheme, recordThemePointer } = await import('../../src/ui/theme.js')
    recordThemePointer({ touches: [{ clientX: 100, clientY: 50 }] })
    toggleTheme({ clientX: 0, clientY: 0, detail: 1 })

    expect(theme.value).toBe('light')
    expect(env.appended).toHaveLength(1)
    expect(env.appended[0].dataset.theme).toBe('dark')
    expect(env.appended[0].getAttribute('aria-hidden')).toBe('true')
    expect(env.overlayAnimate).toHaveBeenCalledWith(
      {
        clipPath: [
          'circle(0px at 100px 50px)',
          `circle(${Math.hypot(900, 750)}px at 100px 50px)`,
        ],
      },
      expect.objectContaining({ duration: 520, fill: 'forwards' }),
    )

    finishAnim()
    await Promise.resolve()
    await Promise.resolve()
    expect(theme.value).toBe('dark')
    expect(env.appended).toHaveLength(0)
    expect(env.root.classList.contains('theme-switching')).toBe(false)
  })

  it('开启 prefers-reduced-motion 时直接切换且不播放动画', async () => {
    const env = setupDom({ reduced: true, hasViewTransition: true })
    const { theme, toggleTheme } = await import('../../src/ui/theme.js')

    toggleTheme({ clientX: 10, clientY: 10, detail: 1 })
    expect(theme.value).toBe('dark')
    expect(env.doc.startViewTransition).not.toHaveBeenCalled()
    expect(env.rootAnimate).not.toHaveBeenCalled()
    expect(env.appended).toHaveLength(0)
  })
})
