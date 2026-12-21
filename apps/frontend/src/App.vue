<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { theme, toggleTheme, recordThemePointer } from './ui/theme.js'
import Icon from './ui/Icon.vue'
import StaffWorkspace from './cases/StaffWorkspace.vue'

const status = ref('正在检查业务 API')
const pending = ref(false)

async function checkHealth() {
  pending.value = true
  status.value = '正在检查业务 API'

  try {
    const response = await fetch('/api/v1/health', {
      signal: AbortSignal.timeout(5000),
    })
    if (!response.ok) {
      throw new Error('业务 API 返回错误')
    }

    const health = await response.json()
    status.value = health.service === 'business-api' && health.status === 'ok'
      ? '后端在线（仅健康检查）'
      : '业务 API 返回异常'
  } catch {
    status.value = '业务 API 暂不可用'
  } finally {
    pending.value = false
  }
}

const diagnostics = ref(null)
function dismiss(event) {
  if (event.key === 'Escape' || (event.type === 'pointerdown' && !diagnostics.value.contains(event.target))) {
    diagnostics.value.open = false
  }
}
onMounted(() => {
  checkHealth()
  document.addEventListener('pointerdown', dismiss)
  document.addEventListener('keydown', dismiss)
})
onUnmounted(() => {
  document.removeEventListener('pointerdown', dismiss)
  document.removeEventListener('keydown', dismiss)
})
</script>

<template>
  <header class="row">
    <svg width="24" height="24" viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="4" aria-hidden="true">
      <path d="M12 4H4v24h8M20 4h8v24h-8"/>
      <path stroke="var(--signal)" d="m10 16 4 4 9-10"/>
    </svg>
    <h1 lang="en">ProofFlow</h1>
    <details ref="diagnostics">
      <summary><span>连接</span>诊断</summary>
      <div class="health">
        <p role="status">{{ status }}</p>
        <button :disabled="pending" @click="checkHealth">重新检查</button>
      </div>
    </details>
    <button
      type="button"
      class="ghost row theme-toggle"
      :aria-label="theme === 'dark' ? '切换浅色主题' : '切换深色主题'"
      :aria-pressed="theme === 'dark'"
      @pointerdown="recordThemePointer"
      @touchstart.passive="recordThemePointer"
      @click="toggleTheme"
    >
      <Icon name="theme" />
    </button>
    <div id="account"></div>
  </header>
  <main><StaffWorkspace /></main>
</template>

<style scoped>
header { padding: 0 var(--gutter); height: 48px; border-bottom: 1px solid var(--rule); }
h1 { font: var(--type-brand); letter-spacing: -.3px; margin-right: auto; }
details { position: relative; color: var(--text-secondary); font: var(--type-caption); }
.health { position: absolute; top: 32px; right: 0; z-index: 4; padding: 16px; background: var(--sheet); box-shadow: var(--raised); width: 192px; }
.health p { margin-bottom: 8px; }
.theme-toggle { touch-action: manipulation; }
#account { min-width: 0; }
@media (max-width: 640px) { details summary span { display: none; } .health { right: -48px; } }
</style>
