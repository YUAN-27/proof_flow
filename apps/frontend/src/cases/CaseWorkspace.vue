<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import CaseEvidencePanel from './CaseEvidencePanel.vue'
import CaseAuditTimeline from './CaseAuditTimeline.vue'
import CaseQueue from './CaseQueue.vue'
import InvestigationRunsPanel from '../runs/InvestigationRunsPanel.vue'
import InvestigationReviewPanel from '../review/InvestigationReviewPanel.vue'
import { createCase, readCase, updateCaseStatus } from './caseApi.js'

const props = defineProps({ staffCredential: { type: Object, default: null } })

const states = {
  OPEN: { label: '待审核', next: 'IN_REVIEW', action: '开始审核' },
  IN_REVIEW: { label: '审核中', next: 'CLOSED', action: '关闭工单' },
  CLOSED: { label: '已关闭' },
}

const badgeClasses = {
  OPEN: 'pf-badge--warning',
  IN_REVIEW: 'pf-badge--info',
  CLOSED: 'pf-badge--success',
}

const queue = ref(null)
const detailHeading = ref(null)
const createCasePanel = ref(null)
const createOpen = ref(false)
const titleEl = ref(null)
const descriptionEl = ref(null)
const titleExpanded = ref(false)
const titleOverflow = ref(false)
const descriptionExpanded = ref(false)
const descriptionOverflow = ref(false)
const selectedInQueue = ref(null)
const auditCount = ref(null)

const token = ref('')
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
const credential = computed(() => props.staffCredential ?? token.value.trim())
const ready = computed(() => Boolean(credential.value) && !pending.value)
const state = computed(() => selected.value ? states[selected.value.status] : null)
const isClosingAction = computed(() => state.value?.next === 'CLOSED')

function onCreateToggle(event) {
  createOpen.value = Boolean(event.target?.open)
}

function measureOverflow() {
  if (titleEl.value && !titleExpanded.value) {
    titleOverflow.value = titleEl.value.scrollHeight > titleEl.value.clientHeight + 1
  }
  if (descriptionEl.value && !descriptionExpanded.value) {
    descriptionOverflow.value = descriptionEl.value.scrollHeight > descriptionEl.value.clientHeight + 1
  }
}

watch(() => selected.value?.id, () => {
  titleExpanded.value = false
  titleOverflow.value = false
  descriptionExpanded.value = false
  descriptionOverflow.value = false
  selectedInQueue.value = null
  auditCount.value = null
})

watch(
  [() => selected.value?.id, () => selected.value?.title, () => selected.value?.description, titleExpanded, descriptionExpanded],
  async () => {
    await nextTick()
    measureOverflow()
  },
  { flush: 'post' },
)

onMounted(() => {
  window.addEventListener('resize', measureOverflow)
})

onUnmounted(() => {
  window.removeEventListener('resize', measureOverflow)
})

function resetSelection() {
  selected.value = null
  requiresRefresh.value = false
  notice.value = null
}

async function focusDetails() {
  await nextTick()
  detailHeading.value?.focus()
}

function displayCase(record) {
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
    queueRevision.value++
    title.value = ''
    description.value = ''
    if (createCasePanel.value) createCasePanel.value.open = false
    createOpen.value = false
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
</script>

<template>
  <section class="workspace" aria-labelledby="workbench-title">
    <div class="workspace-heading" :class="{ 'workspace-heading--compact': Boolean(staffCredential) }">
      <h2 id="workbench-title" :class="{ 'pf-sr-only': Boolean(staffCredential) }">工单工作台</h2>
      <div v-if="!staffCredential" class="credential">
        <label for="case-token">本地联调凭据</label>
        <input
          id="case-token"
          v-model.lazy="token"
          type="password"
          autocomplete="off"
          spellcheck="false"
          aria-describedby="case-token-help"
          :disabled="pending"
          @change="resetSelection"
        >
        <p id="case-token-help" class="pf-muted">输入服务端配置的 Bearer token。</p>
      </div>
    </div>

    <p v-if="notice" class="pf-notice workspace-notice" :class="{ 'pf-notice--error': notice.error }" :role="notice.error ? 'alert' : 'status'">
      {{ notice.text }}
    </p>

    <div class="workspace-grid">
      <aside class="workspace-sidebar pf-surface" :class="{ 'is-creating': createOpen }">
        <details ref="createCasePanel" class="create-case-panel" @toggle="onCreateToggle">
          <summary class="create-summary">
            <span class="create-summary-title">+ 新建工单</span>
            <span class="create-summary-hint" aria-hidden="true">{{ createOpen ? '收起' : '展开' }}</span>
          </summary>
          <form class="create-form" @submit.prevent="submitNewCase">
            <div class="form-field">
              <label for="new-case-title">工单标题</label>
              <input
                id="new-case-title"
                v-model="title"
                type="text"
                required
                :disabled="pending"
                aria-describedby="case-title-limit"
                :aria-invalid="titleTooLong || undefined"
              >
              <p id="case-title-limit" :class="titleTooLong ? 'pf-field-error' : 'pf-muted'" aria-live="polite">
                {{ titleTooLong ? `工单标题超过上限（${titleBytes}/${maxTitleBytes} 字节），请缩短后提交。` : `最多 ${maxTitleBytes} 字节。` }}
              </p>
            </div>
            <div class="form-field">
              <label for="new-case-description">问题描述（选填）</label>
              <textarea
                id="new-case-description"
                v-model="description"
                rows="4"
                :disabled="pending"
                aria-describedby="case-description-limit"
                :aria-invalid="descriptionTooLong || undefined"
              ></textarea>
              <p id="case-description-limit" :class="descriptionTooLong ? 'pf-field-error' : 'pf-muted'" aria-live="polite">
                {{ descriptionTooLong ? '问题描述超过上限，请缩短后提交。' : `最多 ${maxDescriptionLength} 字符。` }}
              </p>
            </div>
            <button class="pf-btn-primary create-submit" type="submit" :disabled="!ready || !title.trim() || titleTooLong || descriptionTooLong">
              {{ action === 'submitNewCase' ? '正在创建…' : '创建工单' }}
            </button>
          </form>
        </details>

        <CaseQueue
          v-if="credential"
          ref="queue"
          :key="staffCredential ? 'staff' : credential"
          :credential="credential"
          :states="states"
          :selected-id="selected?.id"
          :revision="queueRevision"
          :disabled="pending"
          @select="loadCase($event, true)"
          @selected-visible="selectedInQueue = $event"
        />
        <p v-else class="sidebar-placeholder pf-muted">输入本地联调凭据后加载工单队列。</p>
      </aside>

      <section class="detail pf-surface" aria-labelledby="case-detail-title" :aria-busy="pending">
        <div class="detail-topbar">
          <h3 id="case-detail-title" ref="detailHeading" tabindex="-1">工单详情</h3>
          <button v-if="selected" type="button" class="pf-btn-ghost back-btn" @click="queue?.focusSelection()">返回队列</button>
        </div>

        <template v-if="selected">
          <!-- [1] 工单标题、当前状态、主要操作 -->
          <header class="detail-hero">
            <div class="title-block">
              <h4 ref="titleEl" class="case-title" :class="{ 'is-clamped': !titleExpanded }">{{ selected.title }}</h4>
              <button
                v-if="titleOverflow || titleExpanded"
                type="button"
                class="pf-btn-ghost expand-toggle"
                :aria-expanded="titleExpanded"
                @click="titleExpanded = !titleExpanded"
              >
                {{ titleExpanded ? '收起标题' : '展开完整标题' }}
              </button>
            </div>
            <div class="hero-action-bar">
              <span class="pf-badge hero-status-badge" :class="badgeClasses[selected.status] ?? 'pf-badge--neutral'">
                {{ state?.label || selected.status }}
              </span>
              <div class="detail-actions">
                <button
                  v-if="state?.action"
                  :class="isClosingAction ? 'pf-btn-danger-primary' : 'pf-btn-primary'"
                  type="button"
                  :disabled="!ready || requiresRefresh"
                  @click="advanceCase"
                >
                  {{ action === 'advanceCase' ? '正在更新…' : state.action }}
                </button>
                <button type="button" :disabled="!ready" @click="loadCase(selected.id)">刷新工单</button>
              </div>
            </div>
            <p v-if="isClosingAction" class="pf-muted closing-hint">关闭工单为不可逆终态操作，关闭后不可重新打开。</p>
          </header>

          <!-- [2] 辅助元信息 -->
          <div class="detail-meta-band">
            <ol aria-label="工单进度" class="steps">
              <li v-for="(item, key) in states" :key="key" :aria-current="selected.status === key ? 'step' : undefined">
                <span class="step-dot" aria-hidden="true"></span>
                <span>{{ item.label }}</span>
              </li>
            </ol>
            <div class="meta-items">
              <span class="meta-pair">
                <span class="meta-label">工单 ID</span>
                <code class="pf-mono meta-value">{{ selected.id }}</code>
              </span>
              <span class="meta-sep" aria-hidden="true">·</span>
              <span class="meta-pair">
                <span class="meta-label">版本</span>
                <span class="pf-mono meta-value">v{{ selected.version }}</span>
              </span>
            </div>
            <p v-if="selectedInQueue === false" class="pf-notice pf-notice--warning off-filter-notice" role="status">
              该工单当前不在左侧筛选结果中。
            </p>
          </div>

          <!-- [3] 问题描述 -->
          <section v-if="selected.description" class="detail-section description-section" aria-labelledby="case-desc-title">
            <h4 id="case-desc-title" class="section-title">问题描述</h4>
            <p ref="descriptionEl" class="case-description" :class="{ 'is-clamped': !descriptionExpanded }">{{ selected.description }}</p>
            <button
              v-if="descriptionOverflow || descriptionExpanded"
              type="button"
              class="pf-btn-ghost expand-toggle"
              :aria-expanded="descriptionExpanded"
              @click="descriptionExpanded = !descriptionExpanded"
            >
              {{ descriptionExpanded ? '收起全文' : '展开全文' }}
            </button>
          </section>

          <!-- [4] 调查与复核（单点 AI 微光高光入口，本期 data-ai-state="unlinked" 静态占位） -->
          <details :key="selected.id + '-investigation'" class="investigation-details" data-ai-state="unlinked">
            <summary class="investigation-summary">
              <span class="investigation-title-group">
                <span class="ai-spark" aria-hidden="true"></span>
                <span class="investigation-label">调查与复核</span>
              </span>
              <span class="investigation-summary-meta">
                <span class="pf-badge pf-badge--neutral ai-state-pill">待接入</span>
                <span class="disclosure-chevron" aria-hidden="true">▸</span>
              </span>
            </summary>
            <div class="investigation-body">
              <InvestigationRunsPanel />
              <InvestigationReviewPanel />
            </div>
          </details>

          <!-- [5] 证据附件 -->
          <CaseEvidencePanel :key="selected.id" :case-id="selected.id" :credential="credential" />

          <!-- [6] 处理历史（默认折叠，切换工单自动重置） -->
          <details :key="selected.id + '-audit'" class="audit-details">
            <summary class="audit-summary">
              <span>处理历史</span>
              <span v-if="auditCount !== null" class="pf-mono audit-count">({{ auditCount }})</span>
            </summary>
            <CaseAuditTimeline
              :case-id="selected.id"
              :credential="credential"
              :states="states"
              :version="selected.version"
              @count-change="auditCount = $event"
            />
          </details>
        </template>

        <div v-else-if="action === 'loadCase'" class="detail-empty" role="status">
          <p class="pf-muted">正在加载工单…</p>
        </div>
        <div v-else class="detail-empty">
          <p class="detail-empty-title">未选择工单</p>
          <p class="pf-muted">从左侧队列选择一张工单查看详情，或展开左上角「+ 新建工单」创建。</p>
        </div>
      </section>
    </div>
  </section>
</template>

<style scoped>
.workspace-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--pf-space-5);
  margin: var(--pf-space-4) 0;
}

.workspace-heading--compact {
  margin: 0;
}

.workspace-heading h2 {
  font-size: var(--pf-text-lg);
  font-weight: 600;
}

.credential {
  display: grid;
  gap: 0.35rem;
  width: min(100%, 22rem);
}

.credential label {
  font-size: var(--pf-text-sm);
  font-weight: 500;
  color: var(--pf-text-secondary);
}

.workspace-notice {
  margin-bottom: var(--pf-space-3);
}

.workspace-grid {
  display: grid;
  grid-template-columns: minmax(19.5rem, var(--pf-sidebar-width)) minmax(0, 1fr);
  align-items: start;
  gap: var(--pf-space-5);
}

/* 左侧单一 L1 工作区 */
.workspace-sidebar {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.create-case-panel {
  flex: 0 0 auto;
  border-bottom: 1px solid var(--pf-divider-subtle);
}

.create-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2);
  padding: 0.65rem var(--pf-space-4);
  list-style: none;
  cursor: pointer;
  color: var(--pf-accent);
  font-size: var(--pf-text-sm);
  font-weight: 600;
  transition: background-color var(--pf-duration-fast) var(--pf-ease);
}

.create-summary::-webkit-details-marker {
  display: none;
}

.create-summary:hover {
  background: var(--pf-bg-hover);
}

.create-summary:focus-visible {
  outline: 2px solid var(--pf-control-border-focus);
  outline-offset: -2px;
  border-radius: var(--pf-radius-md) var(--pf-radius-md) 0 0;
}

.create-summary-hint {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
  font-weight: 500;
}

.create-form {
  display: grid;
  gap: var(--pf-space-3);
  padding: 0 var(--pf-space-4) var(--pf-space-4);
}

.form-field {
  display: grid;
  gap: 0.3rem;
}

.form-field label {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-sm);
  font-weight: 500;
}

.create-submit {
  justify-self: start;
}

.sidebar-placeholder {
  padding: var(--pf-space-4);
}

/* 常规桌面端 sticky 与单滚动条策略 */
@media (min-width: 58rem) and (min-height: 44rem) {
  .workspace-sidebar {
    position: sticky;
    top: 1rem;
    max-height: calc(100vh - 2rem);
  }

  .workspace-sidebar.is-creating {
    overflow-y: auto;
  }

  .workspace-sidebar.is-creating :deep(.queue-section) {
    flex: none;
  }

  .workspace-sidebar.is-creating :deep(.queue-list) {
    flex: none;
    overflow: visible;
  }
}

/* 中屏 / 1920px 200% 缩放（928px ~ 1199px）略微收窄左栏保障右栏充裕 */
@media (min-width: 58rem) and (max-width: 74.99rem) {
  .workspace-grid {
    grid-template-columns: minmax(18rem, 19.5rem) minmax(0, 1fr);
    gap: var(--pf-space-4);
  }
}

/* 右侧单一 L1 详情工作区 */
.detail {
  padding: var(--pf-space-5) var(--pf-space-6);
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-5);
  align-content: start;
}

.detail-topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-3);
  padding-bottom: var(--pf-space-3);
  border-bottom: 1px solid var(--pf-divider-subtle);
}

.detail-topbar h3 {
  font-size: var(--pf-text-sm);
  font-weight: 600;
  color: var(--pf-text-secondary);
  scroll-margin-top: 1.5rem;
}

.back-btn {
  min-height: 1.875rem;
  padding: 0.25rem 0.65rem;
  font-size: var(--pf-text-xs);
}

/* [1] Hero 焦点区 */
.detail-hero {
  display: grid;
  gap: var(--pf-space-3);
}

.title-block {
  display: grid;
  gap: var(--pf-space-2);
  justify-items: start;
}

.case-title {
  font-size: var(--pf-text-xl);
  font-weight: 600;
  line-height: var(--pf-leading-tight);
  color: var(--pf-text-primary);
  overflow-wrap: anywhere;
  max-width: var(--pf-measure-prose);
}

.case-title.is-clamped {
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.expand-toggle {
  min-height: 1.75rem;
  padding: 0.15rem 0.5rem;
  font-size: var(--pf-text-xs);
  color: var(--pf-accent);
}

.hero-action-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-3);
}

.hero-status-badge {
  padding: 0.2rem 0.65rem;
  font-size: var(--pf-text-xs);
}

.detail-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2);
}

.closing-hint {
  color: var(--pf-danger-text);
}

/* [2] 辅助元信息带 */
.detail-meta-band {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-3);
  padding-top: var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
}

.steps {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-4);
  margin: 0;
  padding: 0;
  list-style: none;
}

.steps li {
  display: inline-flex;
  align-items: center;
  gap: 0.4rem;
  color: var(--pf-text-muted);
  font-size: var(--pf-text-xs);
}

.step-dot {
  width: 0.45rem;
  height: 0.45rem;
  border-radius: var(--pf-radius-pill);
  background: var(--pf-divider-strong);
}

.steps li[aria-current='step'] {
  color: var(--pf-accent);
  font-weight: 600;
}

.steps li[aria-current='step'] .step-dot {
  background: var(--pf-accent);
  box-shadow: 0 0 0 3px var(--pf-selected-bg);
}

.meta-items {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2);
  font-size: var(--pf-text-xs);
  color: var(--pf-text-muted);
}

.meta-pair {
  display: inline-flex;
  align-items: baseline;
  gap: 0.4rem;
  min-width: 0;
}

.meta-label {
  color: var(--pf-text-muted);
}

.meta-value {
  color: var(--pf-text-secondary);
  overflow-wrap: anywhere;
}

.off-filter-notice {
  padding: 0.45rem 0.75rem;
  font-size: var(--pf-text-xs);
}

/* [3] 问题描述 */
.detail-section {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-2);
  justify-items: start;
  padding-top: var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
}

.section-title {
  font-size: var(--pf-text-md);
  font-weight: 600;
  color: var(--pf-text-primary);
}

.case-description {
  max-width: var(--pf-measure-prose);
  color: var(--pf-text-primary);
  font-size: var(--pf-text-base);
  line-height: var(--pf-leading-prose);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.case-description.is-clamped {
  display: -webkit-box;
  -webkit-line-clamp: 7;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

/* [4] 调查与复核：业务语义驱动 AI 微光高光入口 */
.investigation-details {
  border: 1px solid transparent;
  border-radius: var(--pf-radius-sm);
  background:
    linear-gradient(var(--pf-ai-surface), var(--pf-ai-surface)) padding-box,
    linear-gradient(
      120deg,
      var(--pf-divider-strong) 8%,
      var(--pf-ai-prism-1) 34%,
      var(--pf-ai-prism-2) 52%,
      var(--pf-ai-prism-3) 72%,
      var(--pf-divider-strong) 92%
    ) border-box;
  background-size: 100% 100%, 220% 220%;
  background-position: 0% 50%, 25% 50%;
  transition: background-position var(--pf-duration-normal) var(--pf-ease);
}

.investigation-details:hover,
.investigation-details:focus-within {
  background-position: 0% 50%, 60% 50%;
}

/* 仅 RUNNING 且未展开时启用外层缓慢流光（展开时静态，把动态焦点让给最新运行条目） */
.investigation-details[data-ai-state='running']:not([open]) {
  animation: pf-ai-flow var(--pf-duration-ai) linear infinite;
}

.investigation-details[data-ai-state='empty'],
.investigation-details[data-ai-state='loading'],
.investigation-details[data-ai-state='queued'] {
  background: var(--pf-ai-surface);
  border-color: var(--pf-divider-strong);
}

.investigation-details[data-ai-state='failed'],
.investigation-details[data-ai-state='error'] {
  background: var(--pf-ai-surface);
  border-color: var(--pf-danger-border);
}

.investigation-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-3);
  padding: var(--pf-space-3) var(--pf-space-4);
  cursor: pointer;
  list-style: none;
  font-weight: 600;
  color: var(--pf-text-primary);
}

.investigation-summary::-webkit-details-marker {
  display: none;
}

.investigation-summary:focus-visible {
  outline: 2px solid var(--pf-control-border-focus);
  outline-offset: -2px;
  border-radius: var(--pf-radius-sm);
}

.investigation-title-group {
  display: inline-flex;
  align-items: center;
  gap: var(--pf-space-2);
}

.ai-spark {
  width: 0.5rem;
  height: 0.5rem;
  border-radius: var(--pf-radius-pill);
  background: linear-gradient(135deg, var(--pf-ai-prism-1), var(--pf-ai-prism-2), var(--pf-ai-prism-3));
  flex-shrink: 0;
}

.investigation-label {
  font-size: var(--pf-text-md);
}

.investigation-summary-meta {
  display: inline-flex;
  align-items: center;
  gap: var(--pf-space-2);
}

.ai-state-pill {
  font-weight: 500;
}

.disclosure-chevron {
  display: inline-block;
  color: var(--pf-text-muted);
  font-size: 0.75rem;
  line-height: 1;
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.investigation-details[open] .disclosure-chevron {
  transform: rotate(90deg);
}

.investigation-body {
  padding: 0 var(--pf-space-4) var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-4);
}

/* [6] 处理历史默认折叠 */
.audit-details {
  padding-top: var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
}

.audit-summary {
  display: inline-flex;
  align-items: center;
  gap: 0.4rem;
  list-style: none;
  cursor: pointer;
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-sm);
  font-weight: 600;
}

.audit-summary::-webkit-details-marker {
  display: none;
}

.audit-summary::before {
  content: '▸';
  display: inline-block;
  font-size: 0.75rem;
  line-height: 1;
  color: var(--pf-text-muted);
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.audit-details[open] > .audit-summary::before {
  transform: rotate(90deg);
}

.audit-summary:hover {
  color: var(--pf-text-primary);
}

.audit-count {
  color: var(--pf-text-muted);
  font-weight: 500;
}

/* 未选中工单空态 */
.detail-empty {
  padding: clamp(2rem, 8vh, 4rem) var(--pf-space-4);
  display: grid;
  gap: var(--pf-space-2);
  justify-items: center;
  text-align: center;
}

.detail-empty-title {
  color: var(--pf-text-primary);
  font-size: var(--pf-text-md);
  font-weight: 600;
}

/* 窄屏折叠单栏 */
@media (max-width: 57.99rem) {
  .workspace-heading {
    flex-direction: column;
  }

  .workspace-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .detail {
    padding: var(--pf-space-4);
  }
}
</style>
