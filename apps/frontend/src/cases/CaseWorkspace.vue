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
const detailSection = ref(null)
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
const investigationEnabled = false

const token = ref('')
const title = ref('')
const maxTitleBytes = 65535
const titleWarnBytes = 55000
const utf8Encoder = new TextEncoder()
const titleBytes = computed(() => utf8Encoder.encode(title.value.trim()).length)
const titleNearLimit = computed(() => titleBytes.value >= titleWarnBytes)
const titleTooLong = computed(() => titleBytes.value > maxTitleBytes)
const description = ref('')
const maxDescriptionLength = 2000
const descriptionLength = computed(() => Array.from(description.value).length)
const descriptionTooLong = computed(() => descriptionLength.value > maxDescriptionLength)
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
  const isNarrow = window.matchMedia('(max-width: 57.99rem)').matches
  if (isNarrow && detailSection.value) {
    detailSection.value.scrollIntoView({ block: 'start', behavior: 'auto' })
    detailHeading.value?.focus({ preventScroll: true })
  } else {
    detailHeading.value?.focus()
  }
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
            <span class="disclosure-chevron" aria-hidden="true">▸</span>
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
                :aria-describedby="(titleTooLong || titleNearLimit) ? 'case-title-limit' : undefined"
                :aria-invalid="titleTooLong || undefined"
              >
              <p v-if="titleTooLong || titleNearLimit" id="case-title-limit" :class="titleTooLong ? 'pf-field-error' : 'pf-muted'" aria-live="polite">
                {{ titleTooLong ? `工单标题超过上限（${titleBytes}/${maxTitleBytes} 字节），请缩短后提交。` : `已接近标题上限（${titleBytes}/${maxTitleBytes} 字节）。` }}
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
              <p id="case-description-limit" class="field-counter" :class="descriptionTooLong ? 'pf-field-error' : 'pf-muted'" aria-live="polite">
                <span v-if="descriptionTooLong">问题描述超过上限（<span class="pf-mono">{{ descriptionLength }} / {{ maxDescriptionLength }}</span>），请缩短后提交。</span>
                <span v-else class="pf-mono">{{ descriptionLength }} / {{ maxDescriptionLength }}</span>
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

      <section
        ref="detailSection"
        class="detail pf-surface"
        :class="{ 'detail--selected': Boolean(selected) }"
        aria-labelledby="case-detail-title"
        :aria-busy="pending"
      >
        <div class="detail-topbar">
          <h3 id="case-detail-title" ref="detailHeading" tabindex="-1">工单详情</h3>
          <div v-if="selected" class="detail-topbar-actions">
            <button v-if="!state?.action" type="button" class="pf-btn-ghost topbar-btn" :disabled="!ready" @click="loadCase(selected.id)">
              <svg class="pf-btn-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path d="M13.2 8A5.2 5.2 0 1 1 11.7 4.35M13.2 2.8v2.7h-2.7" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
              <span>刷新</span>
            </button>
            <button type="button" class="pf-btn-ghost topbar-btn" @click="queue?.focusSelection()">
              <svg class="pf-btn-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path d="M10 3.5L5.5 8L10 12.5" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
              <span>返回队列</span>
            </button>
          </div>
        </div>

        <template v-if="selected">
          <!-- 离列警示前置至主操作之前，降低误操作其他工单风险 -->
          <p v-if="selectedInQueue === false" class="pf-notice pf-notice--warning off-filter-notice" role="status">
            <svg class="notice-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
              <circle cx="8" cy="8" r="6.25" stroke="currentColor" stroke-width="1.4" />
              <path d="M8 4.8V8.4M8 10.9H8.01" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
            </svg>
            <span>当前查看的工单不在本次筛选结果中。</span>
          </p>

          <!-- [1] 紧凑详情头部：标题与操作同行 + 状态/版本同行 + ID 独立换行友好 -->
          <header class="detail-hero">
            <div class="hero-main-row">
              <div class="title-block">
                <h4 ref="titleEl" class="case-title" :class="{ 'is-clamped': !titleExpanded }">{{ selected.title }}</h4>
                <button
                  v-if="titleOverflow || titleExpanded"
                  type="button"
                  class="pf-btn-ghost expand-toggle"
                  :aria-expanded="titleExpanded"
                  @click="titleExpanded = !titleExpanded"
                >
                  <span>{{ titleExpanded ? '收起标题' : '展开完整标题' }}</span>
                  <svg class="pf-btn-icon expand-chevron" :class="{ 'is-open': titleExpanded }" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                    <path d="M4 6.25L8 10.25L12 6.25" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
                  </svg>
                </button>
              </div>
              <div v-if="state?.action" class="hero-actions-wrap">
                <div class="detail-actions">
                  <button
                    :class="isClosingAction ? 'pf-btn-danger-primary' : 'pf-btn-primary'"
                    type="button"
                    :disabled="!ready || requiresRefresh"
                    @click="advanceCase"
                  >
                    {{ action === 'advanceCase' ? '正在更新…' : state.action }}
                  </button>
                  <button type="button" class="pf-btn-ghost refresh-case-btn" :disabled="!ready" @click="loadCase(selected.id)">
                    <svg class="pf-btn-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                      <path d="M13.2 8A5.2 5.2 0 1 1 11.7 4.35M13.2 2.8v2.7h-2.7" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
                    </svg>
                    <span>刷新</span>
                  </button>
                </div>
                <p v-if="isClosingAction" class="closing-hint">关闭后不可重新打开</p>
              </div>
            </div>

            <div class="hero-meta-row">
              <div class="meta-primary">
                <span class="pf-badge hero-status-badge" :class="badgeClasses[selected.status] ?? 'pf-badge--neutral'">
                  {{ state?.label || selected.status }}
                </span>
                <span class="meta-sep-inline" aria-hidden="true">·</span>
                <span class="meta-pair">
                  <span class="meta-label">版本</span>
                  <span class="pf-mono meta-value">v{{ selected.version }}</span>
                </span>
              </div>
              <span class="meta-sep" aria-hidden="true">·</span>
              <span class="meta-pair meta-id-pair">
                <span class="meta-label">工单 ID</span>
                <code class="pf-mono meta-value">{{ selected.id }}</code>
              </span>
            </div>
          </header>

          <!-- [2] 问题描述 -->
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
              <span>{{ descriptionExpanded ? '收起全文' : '展开全文' }}</span>
              <svg class="pf-btn-icon expand-chevron" :class="{ 'is-open': descriptionExpanded }" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path d="M4 6.25L8 10.25L12 6.25" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
            </button>
          </section>

          <!-- [3] 调查与复核（单点 AI 微光高光入口，本期 data-ai-state="unlinked" 静态占位） -->
          <details :key="selected.id + '-investigation'" class="investigation-details" data-ai-state="unlinked">
            <summary class="investigation-summary">
              <span class="investigation-title-group">
                <svg class="ai-spark-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                  <path
                    d="M6.75 1.5L8.15 5.6L12.25 7L8.15 8.4L6.75 12.5L5.35 8.4L1.25 7L5.35 5.6L6.75 1.5Z"
                    fill="currentColor"
                  />
                  <path
                    class="ai-spark-accent"
                    d="M12.6 10.2L13.25 12.05L15.1 12.7L13.25 13.35L12.6 15.2L11.95 13.35L10.1 12.7L11.95 12.05L12.6 10.2Z"
                    fill="currentColor"
                  />
                </svg>
                <span class="investigation-label">调查与复核</span>
              </span>
              <span class="investigation-summary-meta">
                <span class="pf-badge pf-badge--neutral ai-state-pill">暂未启用</span>
                <span class="disclosure-chevron" aria-hidden="true">▸</span>
              </span>
            </summary>
            <div class="investigation-body">
              <template v-if="investigationEnabled">
                <InvestigationRunsPanel />
                <InvestigationReviewPanel />
              </template>
              <div v-else class="investigation-unlinked">
                <p class="unlinked-title">调查与复核功能暂未启用。</p>
                <p class="pf-muted">启用后可在此查看调查报告、核对证据并进行人工复核。</p>
              </div>
            </div>
          </details>

          <!-- [4] 证据附件 -->
          <CaseEvidencePanel :key="selected.id" :case-id="selected.id" :credential="credential" />

          <!-- [5] 处理历史（默认折叠，整行可点击，切换工单自动重置） -->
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
          <svg class="empty-archive-icon" viewBox="0 0 40 40" fill="none" aria-hidden="true">
            <path d="M9 11.5C9 10.12 10.12 9 11.5 9H17.6L20.4 12H28.5C29.88 12 31 13.12 31 14.5V28.5C31 29.88 29.88 31 28.5 31H11.5C10.12 31 9 29.88 9 28.5V11.5Z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
            <path d="M14.5 19.5H25.5M14.5 24H21.5" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
          </svg>
          <p class="detail-empty-title">未选择工单</p>
          <p class="pf-muted">从工单队列选择一张工单，或新建工单。</p>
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

.create-case-panel[open] > .create-summary .disclosure-chevron {
  transform: rotate(90deg);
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

.field-counter {
  justify-self: end;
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
  padding: var(--pf-space-4) var(--pf-space-6) var(--pf-space-5);
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-4);
  align-content: start;
  scroll-margin-top: 1.25rem;
}

.detail-topbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2) var(--pf-space-3);
  margin-bottom: -0.35rem;
}

.detail-topbar h3 {
  font-size: var(--pf-text-xs);
  font-weight: 600;
  letter-spacing: 0.03em;
  color: var(--pf-text-muted);
  scroll-margin-top: 1.25rem;
}

.detail-topbar-actions {
  display: inline-flex;
  align-items: center;
  gap: var(--pf-space-1);
}

.topbar-btn {
  min-height: 1.875rem;
  padding: 0.25rem 0.55rem;
  font-size: var(--pf-text-xs);
}

.off-filter-notice {
  display: flex;
  align-items: center;
  gap: var(--pf-space-2);
  padding: 0.5rem 0.75rem;
  border-left: 3px solid var(--pf-warning-text);
  font-size: var(--pf-text-xs);
  font-weight: 500;
}

.notice-icon {
  width: 0.9375rem;
  height: 0.9375rem;
  flex-shrink: 0;
}

/* [1] 紧凑详情头部 */
.detail-hero {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 0.65rem;
}

.hero-main-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--pf-space-2) var(--pf-space-4);
}

.title-block {
  flex: 1 1 18rem;
  min-width: 0;
  display: grid;
  gap: var(--pf-space-1);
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
  min-height: 1.875rem;
  padding: 0.2rem 0.5rem;
  margin-left: -0.5rem;
  font-size: var(--pf-text-xs);
  font-weight: 500;
}

.expand-chevron {
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.expand-chevron.is-open {
  transform: rotate(180deg);
}

.hero-actions-wrap {
  flex: 0 0 auto;
  display: grid;
  justify-items: end;
  gap: 0.25rem;
}

.detail-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2);
}

.refresh-case-btn {
  min-height: 2.0625rem;
  padding: 0.4rem 0.65rem;
}

.closing-hint {
  color: var(--pf-danger-text);
  font-size: var(--pf-text-xs);
  font-weight: 500;
  text-align: right;
}

.hero-meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem var(--pf-space-2);
  font-size: var(--pf-text-xs);
  color: var(--pf-text-muted);
}

.meta-primary {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--pf-space-2);
}

.hero-status-badge {
  padding: 0.125rem 0.55rem;
  font-size: var(--pf-text-xs);
}

.meta-pair {
  display: inline-flex;
  align-items: baseline;
  gap: 0.35rem;
  min-width: 0;
}

.meta-label {
  color: var(--pf-text-muted);
  white-space: nowrap;
  flex-shrink: 0;
}

.meta-value {
  color: var(--pf-text-secondary);
  overflow-wrap: anywhere;
}

/* [2] 问题描述 */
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

/* [3] 调查与复核：业务语义驱动 AI 微光高光入口 */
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
  padding: 0.7rem var(--pf-space-4);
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
  gap: 0.45rem;
}

.ai-spark-icon {
  width: 1.0625rem;
  height: 1.0625rem;
  color: var(--pf-ai-prism-1);
  flex-shrink: 0;
}

.ai-spark-accent {
  color: var(--pf-ai-prism-3);
}

.investigation-label {
  font-size: var(--pf-text-md);
  font-weight: 600;
}

.investigation-summary-meta {
  display: inline-flex;
  align-items: center;
  gap: var(--pf-space-2);
}

.ai-state-pill {
  font-weight: 500;
  color: var(--pf-text-muted);
}

.disclosure-chevron {
  display: inline-block;
  color: var(--pf-text-muted);
  font-size: 0.9rem;
  line-height: 1;
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.investigation-details[open] .disclosure-chevron {
  transform: rotate(90deg);
}

.investigation-body {
  padding: var(--pf-space-3) var(--pf-space-4) var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-4);
}

.investigation-unlinked {
  display: grid;
  gap: 0.25rem;
}

.unlinked-title {
  color: var(--pf-text-primary);
  font-size: var(--pf-text-sm);
  font-weight: 500;
}

/* [5] 处理历史默认折叠，整行可点击 */
.audit-details {
  padding-top: var(--pf-space-3);
  border-top: 1px solid var(--pf-divider-subtle);
}

.audit-summary {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  width: calc(100% + 1rem);
  padding: 0.45rem 0.5rem;
  margin: 0 -0.5rem;
  border-radius: var(--pf-radius-sm);
  list-style: none;
  cursor: pointer;
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-sm);
  font-weight: 600;
  transition: background-color var(--pf-duration-fast) var(--pf-ease), color var(--pf-duration-fast) var(--pf-ease);
}

.audit-summary::-webkit-details-marker {
  display: none;
}

.audit-summary::before {
  content: '▸';
  display: inline-block;
  font-size: 0.9rem;
  line-height: 1;
  color: var(--pf-text-muted);
  transition: transform var(--pf-duration-fast) var(--pf-ease);
}

.audit-details[open] > .audit-summary::before {
  transform: rotate(90deg);
}

.audit-summary:hover {
  background: var(--pf-bg-hover);
  color: var(--pf-text-primary);
}

.audit-count {
  color: var(--pf-text-muted);
  font-weight: 500;
}

/* 未选中工单空态 */
.detail-empty {
  min-height: 22rem;
  padding: clamp(2.5rem, 10vh, 5rem) var(--pf-space-4);
  display: grid;
  align-content: center;
  gap: var(--pf-space-2);
  justify-items: center;
  text-align: center;
}

.empty-archive-icon {
  width: 2.5rem;
  height: 2.5rem;
  color: var(--pf-control-border);
  margin-bottom: var(--pf-space-1);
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

  .detail.detail--selected {
    min-height: calc(100dvh - 2.5rem);
  }

  .detail-empty {
    min-height: 14rem;
  }
}

@media (max-width: 36rem) {
  .hero-actions-wrap {
    width: 100%;
    justify-items: start;
  }

  .detail-actions button,
  .topbar-btn,
  .expand-toggle {
    min-height: 2.375rem;
  }

  .closing-hint {
    text-align: left;
  }

  .hero-meta-row {
    flex-direction: column;
    align-items: flex-start;
    gap: 0.4rem;
  }

  .meta-sep {
    display: none;
  }

  .meta-id-pair {
    width: 100%;
  }

  .audit-summary {
    min-height: 2.5rem;
  }
}
</style>
