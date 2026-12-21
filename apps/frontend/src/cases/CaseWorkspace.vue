<script setup>
import { computed, nextTick, onUnmounted, ref } from 'vue'
import CaseEvidencePanel from './CaseEvidencePanel.vue'
import SupplementProgress from './SupplementProgress.vue'
import CaseAuditTimeline from './CaseAuditTimeline.vue'
import CommandPalette from '../ui/CommandPalette.vue'
import Icon from '../ui/Icon.vue'
import StatusMark from '../ui/StatusMark.vue'
import { toggleTheme } from '../ui/theme.js'
import CaseQueue from './CaseQueue.vue'
import AnalysisPanel from '../runs/AnalysisPanel.vue'
import { createCase, listCases, readCase, setCaseArchived, updateCaseStatus } from './caseApi.js'

const props = defineProps({ staffCredential: { type: Object, default: null } })

const states = {
  OPEN: { label: '待审核', next: 'IN_REVIEW', action: '开始审核' },
  IN_REVIEW: { label: '审核中', next: 'CLOSED', action: '关闭工单' },
  CLOSED: { label: '已关闭' },
}

const queue = ref(null)
const detailHeading = ref(null)
const token = ref('')
const draft = ref('')
const demo = ref(null)
const development = import.meta.env.DEV

async function connect() {
  const value = draft.value.trim().replace(/^Bearer\s+/i, '').trim()
  if (!value || pending.value) return
  action.value = 'connect'
  notice.value = null
  try {
    await listCases(value, { limit: 1, offset: 0, query: '' })
    token.value = value
    draft.value = ''
  } catch (error) {
    notice.value = { error: true, text: [401, 403].includes(error.status)
      ? '凭据未通过验证，请核对当前后端的 PROOFFLOW_CASES_TOKEN。'
      : '无法读取工单，请检查后端服务后重试。' }
  } finally {
    action.value = ''
  }
}

async function tryDemo() {
  if (!import.meta.env.DEV || pending.value) return
  const { createDemo } = await import('./demo.js')
  draft.value = ''
  notice.value = null
  demo.value = { demo: createDemo() }
}

function disconnect() {
  if (pending.value || blocked.value) return
  resetSelection()
  token.value = title.value = description.value = ''
  demo.value = null
  status.value = 'OPEN'
}
const title = ref('')
const maxTitleBytes = 65535
const utf8Encoder = new TextEncoder()
const titleBytes = computed(() => utf8Encoder.encode(title.value.trim()).length)
const titleTooLong = computed(() => titleBytes.value > maxTitleBytes)
const description = ref('')
const maxDescriptionLength = 2000
const descriptionTooLong = computed(() => Array.from(description.value).length > maxDescriptionLength)
const queueRevision = ref(0)
const selected = ref(null)
const action = ref('')
const pending = computed(() => Boolean(action.value))
const notice = ref(null)
const requiresRefresh = ref(false)
const credential = computed(() => props.staffCredential ?? demo.value ?? token.value)
const evidence = ref(null)
const blocked = computed(() => evidence.value?.hasPending || evidence.value?.isUploading)
const ready = computed(() => Boolean(credential.value) && !pending.value && !blocked.value)
const state = computed(() => selected.value ? states[selected.value.status] : null)

const status = ref('OPEN')
const showArchived = ref(false)
const narrow = window.matchMedia('(max-width: 1023px)')
const navOpen = ref(!narrow.matches)
function syncNavigation() {
  navOpen.value = !narrow.matches
}
narrow.addEventListener('change', syncNavigation)
onUnmounted(() => narrow.removeEventListener('change', syncNavigation))
const palette = ref(null)
const createDialog = ref(null)
const filters = [
  { key: '', label: '全部事件' },
  ...Object.entries(states).map(([key, item]) => ({ key, label: item.label })),
  { key: 'ARCHIVED', label: '已归档' },
]
function collapseMobile() {
  if (narrow.matches) navOpen.value = false
}
function back() {
  if (pending.value || blocked.value) return
  const previousId = selected.value?.id
  resetSelection()
  nextTick(() => queue.value?.focusSelection(previousId))
}
function filter(key) {
  if (key === 'ARCHIVED') {
    showArchived.value = true
    status.value = ''
  } else {
    showArchived.value = false
    status.value = key
  }
  collapseMobile()
  back()
}
function create() {
  if (!ready.value) return
  collapseMobile()
  notice.value = null
  createDialog.value.showModal()
}
const analysis = ref(null)
const extractions = ref([])
const supplement = ref(null)
function beginSupplement(source) {
  if (supplement.value?.runId !== source.runId) supplement.value = { ...source, ids: [] }
  showView('evidence')
  nextTick(() => document.getElementById('case-evidence-file')?.focus())
}
function openInvestigation() {
  showView('ai')
  analysis.value?.showLatest()
  supplement.value = null
}
async function inspect(id) {
  showView('evidence')
  await nextTick()
  evidence.value?.inspect(id)
}
const view = ref('evidence')
const visitedTabs = ref({ evidence: true, activity: false, ai: false })
const tabs = [
  { icon: 'evidence', label: '证据' },
  { icon: 'activity', label: '活动' },
  { icon: 'ai', label: 'AI 分析' },
]
function showView(key) {
  view.value = key
  if (key in visitedTabs.value) visitedTabs.value[key] = true
  collapseMobile()
  nextTick(() => document.getElementById('view-' + key)?.focus())
}

const commands = computed(() => [
  { label: '切换主题', icon: 'theme', run: toggleTheme },
  { label: '切换侧栏', icon: 'sidebar', run: () => { navOpen.value = !navOpen.value } },
  ...(selected.value ? tabs.map(item => ({ ...item, run: () => showView(item.icon) })) : []),
  ...(ready.value ? [
    { label: '创建工单', icon: 'add', run: create },
    { label: '搜索事件', icon: 'search', run: () => { collapseMobile(); back(); nextTick(() => queue.value?.focusSearch()) } },
    ...filters.map(item => ({ label: item.label, icon: 'events', run: () => filter(item.key) })),
  ] : []),
])

function resetSelection() {
  supplement.value = null
  selected.value = null
  requiresRefresh.value = false
  notice.value = null
}

async function focusDetails() {
  collapseMobile()
  await nextTick()
  detailHeading.value?.focus()
  detailHeading.value?.closest(".detail")?.scrollTo(0, 0)
}

function displayCase(record) {
  if (selected.value?.id !== record.id) {
    view.value = 'evidence'
    visitedTabs.value = { evidence: true, activity: false, ai: false }
    extractions.value = []
    supplement.value = null
  }
  selected.value = record
  requiresRefresh.value = false
}

async function run(name, operation) {
  if (!ready.value) return
  action.value = name
  notice.value = null
  try {
    await operation(credential.value)
  } catch (error) {
    let message = '未收到有效的服务响应，请检查连接后再试。'
    if (error.status === 401) {
      resetSelection()
      message = '凭据无效或工单 API 尚未启用，请检查联调配置。'
    } else if (error.status === 404) {
      resetSelection()
      message = '没有找到此工单，请核对工单 ID。'
    } else if (error.status === 409) {
      requiresRefresh.value = true
      message = error.code === 'VERSION_CONFLICT'
        ? '工单已有更新，请刷新工单后再操作。'
        : '当前状态无法执行此操作，请刷新工单。'
    } else if (error.status === 400) {
      message = '输入无效，请检查工单标题、问题描述或 ID。'
    }
    notice.value = { text: message, error: true }
  } finally {
    action.value = ''
  }
}

function submitNewCase() {
  if (!title.value.trim() || titleTooLong.value || descriptionTooLong.value) return
  return run('submitNewCase', async (credential) => {
    displayCase(await createCase(credential, title.value.trim(), description.value || undefined))
    createDialog.value.close()
    queueRevision.value++
    title.value = ''
    description.value = ''
    await focusDetails()
    notice.value = { text: '工单已创建。' }
  })
}

function loadCase(id, moveFocus = false) {
  const targetId = id.trim()
  if (!targetId) return
  return run('loadCase', async (credential) => {
    if (selected.value?.id !== targetId) resetSelection()
    displayCase(await readCase(credential, targetId))
    if (moveFocus) await focusDetails()
  })
}

function advanceCase() {
  if (!selected.value || requiresRefresh.value || !state.value?.next) return
  const { id, version } = selected.value
  const next = state.value.next
  return run('advanceCase', async (credential) => {
    displayCase(await updateCaseStatus(credential, id, version, next))
    queueRevision.value++
    notice.value = { text: '状态已更新。' }
  })
}

function toggleArchive() {
  if (!selected.value || requiresRefresh.value) return
  const { id, version, archivedAt } = selected.value
  const nextArchived = !archivedAt
  return run('toggleArchive', async (credential) => {
    displayCase(await setCaseArchived(credential, id, version, nextArchived))
    queueRevision.value++
    notice.value = { text: nextArchived ? '工单已归档。' : '工单已取消归档。' }
  })
}
</script>

<template>
  <div v-if="!credential" class="entry">
    <form @submit.prevent="connect">
      <h2>进入售后工作台</h2>
      <p class="muted">当前服务使用本地凭据。验证后可读取和处理真实工单。</p>
      <template v-if="development">
        <button type="button" class="primary" :disabled="pending" @click="tryDemo">打开示例工作区</button>
        <p class="muted">无需凭据 · 示例数据和附件仅保留到刷新或退出</p>
      </template>
      <label for="case-token">本地联调凭据</label>
      <input id="case-token" v-model="draft" type="password" autocomplete="off" spellcheck="false"
        :disabled="pending" placeholder="粘贴 Bearer token" required>
      <p class="muted">使用启动后端时配置的 <code>PROOFFLOW_CASES_TOKEN</code>。本地开发配置通常在项目根目录的 <code>.env.dev</code>。</p>
      <p v-if="notice" role="alert">{{ notice.text }}</p>
      <button type="submit" :disabled="pending">{{ pending ? '正在验证…' : '连接本地服务' }}</button>
    </form>
  </div>
  <section v-else class="workspace" @keydown.esc="collapseMobile" aria-label="工单工作台">
    <CommandPalette ref="palette" :commands="commands" @toggle-sidebar="navOpen = !navOpen" />
    <div class="toolbar row">
      <button
        type="button"
        class="ghost row sidebar-toggle"
        :class="{ open: navOpen }"
        :aria-expanded="navOpen"
        :aria-label="navOpen ? '收起侧栏' : '展开侧栏'"
        :title="navOpen ? '收起侧栏' : '展开侧栏'"
        @click="navOpen = !navOpen"
      ><Icon :name="navOpen ? 'sidebar-open' : 'sidebar'" /></button>
      <h2>售后事件</h2>
      <button class="row commands" aria-label="命令面板" @click="palette.open()"><Icon name="search" /><span>命令</span><kbd>⌘ / Ctrl K</kbd></button>
      <button class="primary row" :disabled="!ready" @click="create"><Icon name="add" />创建工单</button>
    </div>
    <div v-if="!staffCredential" class="credential row">
      <span>{{ demo ? '示例工作区 · 数据仅保留到刷新或退出' : '已连接本地工单服务' }}</span>
      <button class="ghost" :disabled="pending || blocked" @click="disconnect">{{ demo ? '退出示例' : '断开连接' }}</button>
    </div>
    <p v-if="notice" class="notice" :class="{ error: notice.error }" :role="notice.error ? 'alert' : 'status'">
      {{ notice.text }}
    </p>

    <p v-if="blocked" class="attachment-guard" role="status">
      {{ evidence.isUploading ? '附件正在上传。' : evidence.hasError ? '请重试或移除异常附件。' : '请上传或移除待传附件。' }}
      处理后可切换、创建或更新工单。<a href="#case-evidence-title" @click.prevent="showView('evidence')">查看附件</a>
    </p>
    <div class="workspace-grid" :class="{ split: selected }">
      <nav class="nav-shell" :class="{ collapsed: !navOpen }" :aria-hidden="!navOpen || undefined" :inert="!navOpen || undefined" aria-label="事件视图">
        <div class="nav-inner">
          <p class="muted">工作区</p>
          <button v-for="item in filters" :key="item.key" class="row ghost"
            :aria-current="(item.key === 'ARCHIVED' ? showArchived : (!showArchived && status === item.key)) ? 'page' : undefined"
            :disabled="!ready" @click="filter(item.key)">
            <StatusMark v-if="item.key && item.key !== 'ARCHIVED'" :status="item.key" /><Icon v-else name="events" />{{ item.label }}
          </button>
        </div>
      </nav>
      <CaseQueue ref="queue" v-model:status="status" class="queue"
        :credential="credential" :states="states" :selected-id="selected?.id" :revision="queueRevision"
        :archived="showArchived" :disabled="pending || blocked" @select="loadCase($event, true)" />
      <Transition name="detail">
        <section v-if="selected" :key="selected.id" class="panel detail" aria-labelledby="case-detail-title" :aria-busy="pending">
          <div class="detail-heading row">
            <button class="ghost row" :disabled="pending || blocked" @click="back"><Icon name="back" />返回队列</button>
            <code class="truncate" :title="selected.id">{{ selected.id }}</code>
            <button class="ghost row" aria-label="刷新工单" :disabled="!ready" @click="loadCase(selected.id)"><Icon name="refresh" /></button>
          </div>
          <h3 id="case-detail-title" ref="detailHeading" tabindex="-1">{{ selected.title }}</h3>
          <p v-if="selected.description" class="case-description reading">{{ selected.description }}</p>
          <div class="row metadata">
            <StatusMark :status="selected.status" />{{ state?.label || selected.status }}
            <small>版本 {{ selected.version }}</small>
            <small v-if="state?.next === 'CLOSED'">关闭后不可重新打开</small>
            <button v-if="state?.action && !selected.archivedAt" class="primary" :disabled="!ready || requiresRefresh" @click="advanceCase">
              {{ action === 'advanceCase' ? '正在更新…' : state.action }}
            </button>
            <button v-if="!credential.demo" type="button" class="ghost" :disabled="!ready || requiresRefresh" @click="toggleArchive">
              {{ action === 'toggleArchive' ? '处理中…' : (selected.archivedAt ? '取消归档' : '归档') }}
            </button>
          </div>
          <div class="tabs row" role="group" aria-label="事件详情视图">
            <button v-for="item in tabs" :id="'view-' + item.icon" :key="item.icon"
              class="ghost row" :aria-pressed="view === item.icon" @click="showView(item.icon)">
              <Icon :name="item.icon" />{{ item.label }}
              <small v-if="item.icon === 'ai'" aria-hidden="true">{{ analysis?.summary }}</small>
            </button>
          </div>
          <SupplementProgress v-if="supplement && view === 'evidence'" :source="supplement"
            :extractions="extractions" :latest="analysis?.latest" :busy="analysis?.busy || evidence?.isUploading"
            @open="openInvestigation" @dismiss="supplement = null" />
          <CaseEvidencePanel v-show="view === 'evidence'" ref="evidence" @extractions="extractions = $event" :disabled="pending" :key="selected.id"
            @uploaded="supplement?.ids.push($event)"
            :case-id="selected.id" :credential="credential" />
          <CaseAuditTimeline v-if="visitedTabs.activity" v-show="view === 'activity'" :case-id="selected.id" :credential="credential"
            :states="states" :version="selected.version" />
          <AnalysisPanel v-if="visitedTabs.ai" ref="analysis" :open="view === 'ai'" :extractions="extractions" @inspect="inspect" @supplement="beginSupplement"
            v-show="view === 'ai'" :key="selected.id + '-analysis'" :case-id="selected.id" :credential="credential" />
        </section>
      </Transition>
    </div>
    <dialog ref="createDialog" aria-label="创建工单" @cancel="pending && $event.preventDefault()">
        <form class="panel" @submit.prevent="submitNewCase">
          <div class="row"><h3>创建工单</h3><button class="ghost" type="button" aria-label="取消创建" :disabled="pending" @click="createDialog.close()"><Icon name="close" /></button></div>
          <p v-if="notice?.error" role="alert">{{ notice.text }}</p>
          <label for="new-case-title">工单标题</label>
          <input id="new-case-title" autofocus v-model="title" type="text" required :disabled="pending"
            aria-describedby="case-title-limit" :aria-invalid="titleTooLong || undefined">
          <p id="case-title-limit" :class="titleTooLong ? 'field-error' : 'muted'" aria-live="polite">
            {{ titleTooLong ? `工单标题超过上限（${titleBytes}/${maxTitleBytes} 字节），请缩短后提交。` : `最多 ${maxTitleBytes} 字节。` }}
          </p>
          <label for="new-case-description">问题描述（选填）</label>
          <textarea id="new-case-description" v-model="description" rows="4" :disabled="pending"
            aria-describedby="case-description-limit" :aria-invalid="descriptionTooLong || undefined"></textarea>
          <p id="case-description-limit" :class="descriptionTooLong ? 'field-error' : 'muted'" aria-live="polite">
            {{ descriptionTooLong ? '问题描述超过上限，请缩短后提交。' : `最多 ${maxDescriptionLength} 字符。` }}
          </p>
          <button class="primary" type="submit" :disabled="!ready || !title.trim() || titleTooLong || descriptionTooLong">
            {{ action === 'submitNewCase' ? '正在创建…' : '创建工单' }}
          </button>
        </form>
    </dialog>
  </section>
</template>

<style scoped>
.workspace { height: calc(100dvh - 48px); display: flex; flex-direction: column; background: var(--sheet); }
.toolbar, .credential { padding: 8px var(--gutter); border-bottom: 1px solid var(--rule); }
.sidebar-toggle { transition: background-color 180ms ease, color 180ms ease; }
.sidebar-toggle.open { background: var(--wash); color: var(--text-primary); }
.sidebar-toggle:not(.open) { color: var(--text-secondary); }
.toolbar h2 { font: var(--type-component); margin-right: auto; }
.commands { color: var(--text-secondary); font: var(--type-caption); }
.credential { background: var(--tint); color: var(--text-accent); font: var(--type-caption); justify-content: space-between; padding-block: 4px; }
.credential button { flex: none; }
.entry { padding: clamp(24px, 10vh, 112px) 16px; }
.entry form { margin: auto; padding: 28px; max-width: 440px; background: var(--sheet); border: 1px solid var(--rule); border-radius: 10px; overflow-wrap: anywhere; }
.entry button { margin-top: 12px; padding: 9px; }
.entry label { border-top: 1px solid var(--rule); padding-top: 20px; }
.entry input { padding: 10px; }
.workspace-grid { display: flex; min-height: 0; flex: 1; position: relative; overflow: hidden; }
.nav-shell {
  width: var(--sidebar);
  flex: 0 0 var(--sidebar);
  overflow: hidden;
  background: var(--paper);
  border-right: 1px solid var(--rule);
  transition: width 260ms cubic-bezier(0.22, 1, 0.36, 1),
    flex-basis 260ms cubic-bezier(0.22, 1, 0.36, 1),
    opacity 200ms ease,
    border-color 200ms ease;
}
.nav-shell.collapsed {
  width: 0;
  flex-basis: 0;
  opacity: 0;
  border-right-color: transparent;
  pointer-events: none;
}
.nav-inner {
  width: var(--sidebar);
  height: 100%;
  padding: 16px 10px;
  overflow: auto;
  transform: translateX(0);
  transition: transform 260ms cubic-bezier(0.22, 1, 0.36, 1);
}
.nav-shell.collapsed .nav-inner { transform: translateX(-14px); }
nav p { margin: 4px 10px 8px; color: var(--text-tertiary); }
nav button { font: var(--type-nav); width: 100%; margin-bottom: 2px; gap: 12px; }
nav button[aria-current] { background: var(--tint); color: var(--text-accent); font-weight: var(--weight-emphasis); }
.queue { flex: 1; }
.split .queue { flex: 0 0 320px; border-right: 1px solid var(--rule); }
.detail { flex: 1; min-width: 0; overflow: auto; padding: var(--gutter); overflow-wrap: anywhere; contain: layout style; }
.detail-enter-active { transition: transform 240ms cubic-bezier(0.22, 1, 0.36, 1), opacity 200ms ease; will-change: transform, opacity; }
.detail-leave-active { transition: transform 160ms ease, opacity 140ms ease; will-change: transform, opacity; }
.detail-enter-from { opacity: 0; transform: translateX(18px); }
.detail-leave-to { opacity: 0; transform: translateX(12px); }
dialog { width: 480px; }
form { display: grid; gap: 8px; padding: 20px; }
form .row { justify-content: space-between; }
form label { margin-top: 8px; }
form button.primary { justify-self: end; }
.field-error { color: var(--danger); }
.notice, .attachment-guard { padding: 8px var(--gutter); background: var(--tint); font: var(--type-list); }
.notice.error { background: var(--alert); }
.detail-heading { color: var(--text-secondary); }
.detail-heading button { flex: none; }
.detail-heading button:last-child, .metadata button { margin-left: auto; }
.detail h3 { font: var(--type-section); text-wrap: pretty; margin: 16px 0 8px; }
.case-description { white-space: pre-wrap; color: var(--text-primary); }
.metadata { margin: 16px 0; flex-wrap: wrap; font: var(--type-list); }
.metadata small { border-left: 1px solid var(--rule); padding-left: 10px; }
.tabs { border-bottom: 1px solid var(--rule); margin-bottom: 16px; gap: 4px; flex-wrap: wrap; }
.tabs button { font: var(--type-nav); padding: 10px 8px; color: var(--text-secondary); border-radius: 0; }
.tabs [aria-pressed=true] { box-shadow: inset 0 -2px var(--accent); color: var(--text-accent); font-weight: var(--weight-emphasis); }
@media (max-width: 1023px) {
  .nav-shell {
    position: absolute;
    inset: 0 auto 0 0;
    z-index: 2;
    width: var(--sidebar);
    flex: none;
    box-shadow: var(--raised);
    transform: translateX(0);
    transition: transform 240ms cubic-bezier(0.22, 1, 0.36, 1), opacity 200ms ease;
  }
  .nav-shell.collapsed {
    width: var(--sidebar);
    opacity: 0;
    transform: translateX(-100%);
    pointer-events: none;
  }
  .nav-shell.collapsed .nav-inner { transform: none; }
  .split .queue { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .sidebar-toggle,
  .nav-shell,
  .nav-inner,
  .detail-enter-active,
  .detail-leave-active {
    transition: none !important;
  }
}
@media (max-width: 600px) {
  .commands span, kbd { display: none; }
  .toolbar { gap: 4px; }
  .toolbar button { padding-inline: 6px; }
}
</style>
