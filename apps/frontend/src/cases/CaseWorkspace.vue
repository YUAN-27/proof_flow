<script setup>
import { computed, nextTick, ref } from 'vue'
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

const queue = ref(null)
const detailHeading = ref(null)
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
    <div class="workspace-heading">
      <h2 id="workbench-title">工单工作台</h2>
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
        <p id="case-token-help" class="muted">输入服务端配置的 Bearer token。</p>
      </div>
    </div>

    <p v-if="notice" class="notice" :class="{ error: notice.error }" :role="notice.error ? 'alert' : 'status'">
      {{ notice.text }}
    </p>

    <div class="workspace-grid">
      <div class="actions">
        <CaseQueue v-if="credential" ref="queue" class="panel" :key="staffCredential ? 'staff' : credential"
          :credential="credential" :states="states" :selected-id="selected?.id" :revision="queueRevision"
          :disabled="pending" @select="loadCase($event, true)" />
        <form class="panel" @submit.prevent="submitNewCase">
          <h3>创建工单</h3>
          <label for="new-case-title">工单标题</label>
          <input id="new-case-title" v-model="title" type="text" required :disabled="pending"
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
      </div>

      <section class="panel detail" aria-labelledby="case-detail-title" :aria-busy="pending">
        <div class="detail-heading">
          <h3 id="case-detail-title" ref="detailHeading" tabindex="-1">工单详情</h3>
          <button v-if="selected" type="button" @click="queue?.focusSelection()">返回队列</button>
        </div>
        <template v-if="selected">
          <h4>{{ selected.title }}</h4>
          <p v-if="selected.description" class="case-description">{{ selected.description }}</p>
          <ol aria-label="工单进度" class="steps">
            <li v-for="(item, key) in states" :key="key" :aria-current="selected.status === key ? 'step' : undefined">
              {{ item.label }}
            </li>
          </ol>
          <dl>
            <dt>工单 ID</dt><dd class="case-id">{{ selected.id }}</dd>
            <dt>当前状态</dt><dd>{{ state?.label || selected.status }}</dd>
            <dt>版本</dt><dd>{{ selected.version }}</dd>
          </dl>
          <div class="detail-actions">
            <button v-if="state?.action" class="primary" type="button" :disabled="!ready || requiresRefresh" @click="advanceCase">
              {{ action === 'advanceCase' ? '正在更新…' : state.action }}
            </button>
            <button type="button" :disabled="!ready" @click="loadCase(selected.id)">刷新工单</button>
          </div>
          <CaseAuditTimeline :case-id="selected.id" :credential="credential" :states="states" :version="selected.version" />
          <CaseEvidencePanel :key="selected.id" :case-id="selected.id" :credential="credential" />
          <details :key="selected.id + '-investigation'" class="investigation-details">
            <summary>调查与复核</summary>
            <InvestigationRunsPanel />
            <InvestigationReviewPanel />
          </details>
        </template>
        <p v-else-if="action === 'loadCase'" class="muted" role="status">正在加载工单…</p>
        <p v-else class="muted">从队列选择一张工单，或创建新工单。</p>
      </section>
    </div>
  </section>
</template>

<style scoped>
.workspace-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 1.25rem;
  margin: 2rem 0 1.25rem;
}

h2, h3, h4, p { margin: 0; }
h2 { font-size: clamp(1.6rem, 4vw, 2.2rem); }
h3 { font-size: 1rem; }
h4 { margin-top: 1.25rem; font-size: 1.35rem; overflow-wrap: anywhere; }
.muted { color: #536278; font-size: 0.875rem; }
.credential { width: min(100%, 20rem); }
.credential p { margin-top: 0.35rem; }

.workspace-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.55fr); gap: 1rem; }
.actions { display: grid; gap: 1rem; align-content: start; }
.panel { min-width: 0; padding: 1.25rem; border: 1px solid #dbe3ed; border-radius: 0.75rem; background: #fff; }
.panel > .muted { margin-top: 1rem; }
form { display: grid; gap: 0.6rem; }
form h3 { margin-bottom: 0.35rem; }
form button { justify-self: start; margin-top: 0.35rem; }
label { display: block; font-size: 0.875rem; font-weight: 600; }
input, textarea { box-sizing: border-box; width: 100%; padding: 0.6rem 0.7rem; border: 1px solid #aab8c9; border-radius: 0.4rem; font: inherit; }
textarea { resize: vertical; }
textarea:focus-visible { outline: 2px solid #315f9d; outline-offset: 2px; }
.field-error { color: #852c23; }
.primary { color: #fff; background: #174782; border-color: #174782; }
.primary:not(:disabled):hover { background: #103764; }
.notice { margin-bottom: 1rem; padding: 0.65rem 0.85rem; border-radius: 0.4rem; background: #e6f1e9; color: #234c34; }
.notice.error { background: #fce9e6; color: #852c23; }

.steps { display: flex; flex-wrap: wrap; gap: 0.4rem; margin: 1rem 0; padding: 0; list-style: none; }
.steps li { padding: 0.25rem 0.55rem; border-radius: 0.3rem; background: #edf1f6; color: #46566b; font-size: 0.85rem; }
.steps [aria-current] { background: #dceafd; color: #173e70; font-weight: 700; }
dl { display: grid; grid-template-columns: max-content 1fr; gap: 0.65rem 0.9rem; margin: 1.25rem 0; }
dt { color: #536278; }
dd { margin: 0; overflow-wrap: anywhere; }
.case-id { font: 0.875rem/1.6 ui-monospace, monospace; }
.case-description { margin-top: 0.5rem; white-space: pre-wrap; overflow-wrap: anywhere; }
.detail-heading { display: flex; align-items: center; justify-content: space-between; gap: .75rem; }
.detail-actions { display: flex; flex-wrap: wrap; gap: 0.55rem; }

.investigation-details { margin-top: 1.35rem; padding-top: 1rem; border-top: 1px solid #dbe3ed; }
.investigation-details summary { cursor: pointer; font-weight: 600; }

@media (max-width: 45rem) {
  .workspace-heading { flex-direction: column; }
  .workspace-grid { grid-template-columns: 1fr; }
}
</style>
