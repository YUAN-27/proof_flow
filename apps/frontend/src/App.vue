<script setup>
import { onMounted, ref } from 'vue'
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
      ? '业务 API 已连接'
      : '业务 API 返回异常'
  } catch {
    status.value = '业务 API 暂不可用'
  } finally {
    pending.value = false
  }
}

onMounted(checkHealth)
</script>

<template>
  <main class="app-shell">
    <header class="app-header">
      <div class="brand">
        <h1>Proof<span class="brand-join">Flow</span></h1>
        <span class="brand-divider" aria-hidden="true"></span>
        <span class="brand-sub">Investigator</span>
      </div>
      <div id="app-header-actions" class="header-actions"></div>
    </header>
    <StaffWorkspace />
    <footer class="app-footer">
      <details class="diagnostics">
        <summary>连接诊断</summary>
        <div class="health">
          <p role="status">{{ status }}</p>
          <button type="button" class="pf-btn-ghost" :disabled="pending" @click="checkHealth">重新检查</button>
        </div>
      </details>
    </footer>
  </main>
</template>

<style scoped>
.app-shell {
  max-width: var(--pf-container-max);
  margin: 0 auto;
  padding: 0 var(--pf-space-6) var(--pf-space-8);
}

.app-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2) var(--pf-space-4);
  min-height: 3.75rem;
  padding: var(--pf-space-3) 0;
  margin-bottom: var(--pf-space-4);
  border-bottom: 1px solid var(--pf-divider-subtle);
}

.header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2) var(--pf-space-3);
  margin-left: auto;
}

.header-actions:empty {
  display: none;
}

.brand {
  display: flex;
  align-items: center;
  gap: var(--pf-space-3);
}

h1 {
  font-family: var(--pf-font-display);
  font-size: 1.5rem;
  font-weight: 600;
  font-optical-sizing: auto;
  line-height: 1.15;
  letter-spacing: -0.005em;
  color: var(--pf-text-primary);
}

.brand-join {
  margin-left: 0.055em;
}

.brand-divider {
  width: 1px;
  height: 1rem;
  background: var(--pf-divider-strong);
  flex-shrink: 0;
}

.brand-sub {
  color: var(--pf-text-muted);
  font-family: var(--pf-font-sans);
  font-size: var(--pf-text-xs);
  font-weight: 500;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  padding-top: 0.1rem;
}

.app-footer {
  margin-top: var(--pf-space-6);
  padding-top: var(--pf-space-3);
  border-top: 1px solid var(--pf-divider-subtle);
}

.diagnostics {
  color: var(--pf-text-muted);
  font-size: var(--pf-text-xs);
}

.diagnostics summary {
  display: inline-flex;
  align-items: center;
  gap: 0.35rem;
  list-style: none;
  cursor: pointer;
  color: var(--pf-text-muted);
  font-weight: 500;
}

.diagnostics summary::-webkit-details-marker {
  display: none;
}

.diagnostics summary::before {
  content: '▸';
  display: inline-block;
  font-size: 0.9rem;
  line-height: 1;
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.diagnostics[open] > summary::before {
  transform: rotate(90deg);
}

.diagnostics summary:hover {
  color: var(--pf-text-secondary);
}

.health {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-3);
  margin-top: var(--pf-space-2);
}

.health p {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
}

@media (max-width: 48rem) {
  .app-shell {
    padding: 0 var(--pf-space-4) var(--pf-space-6);
  }

  .app-header {
    min-height: 3.5rem;
    padding: 0.65rem 0;
    margin-bottom: var(--pf-space-3);
  }
}
</style>
