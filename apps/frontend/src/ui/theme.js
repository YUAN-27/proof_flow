import { ref } from 'vue'

const key = 'proof-flow.theme'
const system = window.matchMedia('(prefers-color-scheme: dark)')
function initial() {
  try {
    const value = localStorage.getItem(key)
    if (['dark', 'light'].includes(value)) return value
  } catch { /* Storage may be unavailable. */ }
  return system.matches ? 'dark' : 'light'
}
export const theme = ref(initial())
document.documentElement.dataset.theme = theme.value
export function toggleTheme() {
  theme.value = theme.value === 'light' ? 'dark' : 'light'
  document.documentElement.dataset.theme = theme.value
  try { localStorage.setItem(key, theme.value) } catch { /* Keep the in-memory choice. */ }
}
