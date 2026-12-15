<script setup>
import { onMounted, ref } from 'vue'
import CaseWorkspace from './LegacyCaseWorkspace.vue'
import { currentStaff, loginStaff, logoutStaff } from './staffApi.js'

const mode = ref('checking')
const staff = ref(null)
const username = ref('')
const password = ref('')
const busy = ref(false)
const notice = ref('')

function sessionExpired() {
  staff.value = null
  notice.value = '会话已过期，请重新登录。'
}

const credential = { expired: sessionExpired }

async function initialize() {
  mode.value = 'checking'
  try {
    staff.value = await currentStaff()
    mode.value = 'staff'
  } catch (error) {
    if (error.status === 401) mode.value = 'staff'
    else if (error.status === 404) mode.value = 'legacy'
    else mode.value = 'unavailable'
  }
}

async function login() {
  if (busy.value) return
  busy.value = true
  notice.value = ''
  try {
    await loginStaff(username.value.trim(), password.value)
    staff.value = await currentStaff()
  } catch (error) {
    notice.value = error.status === 401 ? '登录失败，请核对客服账号和密码。' : '登录服务暂不可用，请重试。'
  } finally {
    password.value = ''
    busy.value = false
  }
}

async function logout() {
  if (busy.value) return
  busy.value = true
  notice.value = ''
  try {
    await logoutStaff()
    staff.value = null
  } catch {
    notice.value = '退出未确认，请重试。'
  } finally {
    busy.value = false
  }
}

onMounted(initialize)
</script>

<template>
  <CaseWorkspace v-if="mode === 'legacy'" />
  <template v-else-if="mode === 'staff'">
    <Teleport v-if="staff" defer to="#app-header-actions">
      <div class="staff-bar">
        <span class="staff-identity">
          <span class="staff-role">当前客服</span>
          <span aria-hidden="true">·</span>
          <code class="pf-mono staff-actor">{{ staff.actorId }}</code>
        </span>
        <button type="button" class="pf-btn-ghost staff-logout" :disabled="busy" @click="logout">退出登录</button>
      </div>
    </Teleport>
    <div v-if="!staff" class="staff-login-wrap">
      <form class="staff-login pf-surface" @submit.prevent="login">
        <div class="login-heading">
          <h2>客服登录</h2>
          <p class="pf-muted">登录工单调查与人工复核工作台。</p>
        </div>
        <p v-if="notice" class="pf-notice pf-notice--error" role="alert">{{ notice }}</p>
        <div class="field">
          <label for="staff-username">账号</label>
          <input id="staff-username" v-model="username" autocomplete="username" maxlength="64" required :disabled="busy">
        </div>
        <div class="field">
          <label for="staff-password">密码</label>
          <input id="staff-password" v-model="password" type="password" autocomplete="current-password" required :disabled="busy">
        </div>
        <button type="submit" class="pf-btn-primary login-submit" :disabled="busy">{{ busy ? '正在登录…' : '登录' }}</button>
      </form>
    </div>
    <p v-if="staff && notice" class="pf-notice pf-notice--error staff-notice" role="alert">{{ notice }}</p>
    <CaseWorkspace v-if="staff" :staff-credential="credential" />
  </template>
  <p v-else-if="mode === 'checking'" class="state-message pf-muted" role="status">正在检查登录状态…</p>
  <div v-else class="state-fallback pf-surface">
    <p class="pf-notice pf-notice--error" role="alert">无法检查登录状态，请确认服务连接后重试。</p>
    <button type="button" @click="initialize">重试</button>
  </div>
</template>

<style scoped>
.staff-bar {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2) var(--pf-space-3);
}

.staff-identity {
  display: inline-flex;
  align-items: center;
  gap: 0.35rem;
  color: var(--pf-text-muted);
  font-size: var(--pf-text-xs);
  white-space: nowrap;
}

.staff-role {
  color: var(--pf-text-muted);
}

.staff-actor {
  color: var(--pf-text-primary);
  font-size: var(--pf-text-xs);
  font-weight: 500;
}

.staff-logout {
  min-height: 1.875rem;
  padding: 0.25rem 0.65rem;
  font-size: var(--pf-text-xs);
  color: var(--pf-text-secondary);
}

.staff-logout:not(:disabled):hover {
  color: var(--pf-text-primary);
}

.staff-notice {
  margin-bottom: var(--pf-space-3);
}

.staff-login-wrap {
  padding: clamp(2rem, 8vh, 4.5rem) 0;
}

.staff-login {
  display: grid;
  gap: var(--pf-space-4);
  max-width: 24rem;
  margin: 0 auto;
  padding: var(--pf-space-6);
  box-shadow: var(--pf-shadow-elevated);
}

.login-heading {
  display: grid;
  gap: var(--pf-space-1);
}

.login-heading h2 {
  font-size: var(--pf-text-lg);
  font-weight: 600;
  color: var(--pf-text-primary);
}

.field {
  display: grid;
  gap: 0.35rem;
}

.field label {
  font-size: var(--pf-text-sm);
  font-weight: 500;
  color: var(--pf-text-secondary);
}

.login-submit {
  width: 100%;
  margin-top: var(--pf-space-1);
  min-height: 2.375rem;
}

.state-message {
  margin: var(--pf-space-6) 0;
}

.state-fallback {
  display: grid;
  gap: var(--pf-space-3);
  justify-items: start;
  max-width: 28rem;
  margin: var(--pf-space-6) auto;
  padding: var(--pf-space-5);
}
</style>
