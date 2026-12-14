<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { downloadEvidence, listEvidence, listExtractions, uploadEvidence } from './caseApi.js'

const props = defineProps({
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const emit = defineEmits(['extractions'])
const maxFileBytes = 10 * 1024 * 1024
const imageTypes = ['image/png', 'image/jpeg']
const requests = new AbortController()
const entries = ref(null)
const unsupported = ref(false)
const preview = ref(null)
const file = ref(null)
const fileInput = ref(null)
const operationName = ref('')
const uploadProgress = ref(null)
const busy = computed(() => Boolean(operationName.value))
const fileError = computed(() => {
  const selected = file.value
  if (!selected) return ''
  if (!selected.size) return '文件为空，请重新选择。'
  if (selected.size > maxFileBytes) return '单个文件不能超过 10 MiB。'
  if (selected.type && !['application/pdf', ...imageTypes].includes(selected.type)) {
    return '请选择 PDF、PNG 或 JPEG 文件。'
  }
  return ''
})
const notice = ref(null)

const errors = {
  400: '文件为空或文件名无效。',
  401: '凭据已失效，请重新登录或检查联调凭据。',
  403: '上传请求被拒绝，请刷新页面后再试。',
  404: '工单或附件不存在，或当前服务尚未启用附件 API。',
  405: '当前服务未启用该附件操作。',
  413: '单个文件不能超过 10 MiB。',
  415: '请选择 PDF、PNG 或 JPEG 文件。',
  503: '当前附件存储空间已满。',
}

async function run(name, operation) {
  if (busy.value) return
  operationName.value = name
  notice.value = null
  try {
    await operation(requests.signal)
  } catch (error) {
    if (!requests.signal.aborted) {
      if (name === 'refresh' && (error.status === 404 || error.status === 405)) {
        unsupported.value = true
        entries.value = null
        closePreview()
        return
      }
      const uploadFallback = error.name === 'TimeoutError'
        ? '等待上传结果超时，请先刷新附件确认是否已上传，再决定是否重试。'
        : '未能确认上传结果，请先刷新附件确认是否已上传，再决定是否重试。'
      const message = errors[error.status] || (name === 'upload' ? uploadFallback : '附件请求失败，请检查连接后重试。')
      notice.value = { text: message, error: true }
      if (error.status === 401) {
        entries.value = null
        closePreview()
      }
    }
  } finally {
    operationName.value = ''
  }
}

function refresh() {
  unsupported.value = false
  return run('refresh', async (signal) => {
    const records = await listEvidence(props.credential, props.caseId, signal)
    if (signal.aborted) return
    entries.value = records
    if (preview.value && !records.some((record) => record.id === preview.value.id)) closePreview()
  })
}

function selectFile(event) {
  file.value = event.target.files[0] || null
  notice.value = null
}

function upload() {
  if (busy.value || entries.value === null || !file.value) return
  if (fileError.value) return
  uploadProgress.value = null
  return run('upload', async (signal) => {
    const created = await uploadEvidence(props.credential, props.caseId, file.value, signal, (percent) => {
      uploadProgress.value = percent
    })
    if (signal.aborted) return
    entries.value = [...entries.value, created]
    file.value = null
    fileInput.value.value = ''
    notice.value = { text: `已上传 ${created.filename}。` }
  })
}

function closePreview() {
  if (!preview.value) return
  URL.revokeObjectURL(preview.value.url)
  preview.value = null
}

function previewFailed() {
  closePreview()
  notice.value = { text: '无法显示图片，请尝试下载查看。', error: true }
}

function togglePreview(entry) {
  if (!imageTypes.includes(entry.contentType)) return
  if (preview.value?.id === entry.id) {
    closePreview()
    return
  }
  return run('preview', async (signal) => {
    closePreview()
    const blob = await downloadEvidence(props.credential, props.caseId, entry.id, signal)
    if (signal.aborted) return
    if (!blob.size || (blob.type !== 'application/octet-stream' && blob.type !== entry.contentType)) {
      previewFailed()
      return
    }
    // The download endpoint serves octet-stream. Use the image type detected by the server at upload.
    const image = blob.slice(0, blob.size, entry.contentType)
    preview.value = { id: entry.id, url: URL.createObjectURL(image) }
  })
}

function download(entry) {
  return run('download', async (signal) => {
    const blob = await downloadEvidence(props.credential, props.caseId, entry.id, signal)
    if (signal.aborted) return
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = entry.filename
    document.body.append(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 30000)
  })
}

function fileTypeTag(contentType) {
  if (contentType === 'application/pdf') return 'PDF'
  if (contentType === 'image/png') return 'PNG'
  if (contentType === 'image/jpeg') return 'JPG'
  return 'FILE'
}

function sizeLabel(bytes) {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`
}

const states = ref(new Map())
const statusError = ref(false)
const labels = {
  QUEUED: '等待识别', RUNNING: '正在识别', SUCCEEDED: '已提取文字', FAILED: '无法识别，请核对原件',
}

watch(entries, (records, _, onCleanup) => {
  const controller = new AbortController()
  let timer
  onCleanup(() => {
    controller.abort()
    clearTimeout(timer)
  })
  statusError.value = false
  if (!records?.length) {
    states.value = new Map()
    emit('extractions', [])
    return
  }

  async function poll() {
    try {
      const results = await listExtractions(props.credential, props.caseId, controller.signal)
      if (controller.signal.aborted) return
      states.value = new Map(results.map(item => [item.evidenceId, item.state]))
      emit('extractions', results)
      if (results.some(item => ['RUNNING', 'QUEUED'].includes(item.state))) {
        timer = setTimeout(poll, 3000)
      }
    } catch (cause) {
      if (controller.signal.aborted) return
      statusError.value = ![404, 405].includes(cause.status)
      states.value = new Map()
      emit('extractions', [])
    }
  }
  poll()
})

async function inspect(id) {
  if (busy.value) return
  const entry = entries.value?.find(record => record.id === id)
  if (!entry) {
    notice.value = { text: '附件不在当前列表，请刷新附件后重试。', error: true }
    return
  }
  const row = document.getElementById('attachment-' + id)
  row?.focus()
  if (imageTypes.includes(entry.contentType)) {
    if (preview.value?.id !== id) await togglePreview(entry)
  } else {
    await download(entry)
  }
}

defineExpose({ inspect })
onMounted(refresh)
onUnmounted(() => {
  requests.abort()
  closePreview()
})
</script>

<template>
  <section class="attachments" aria-labelledby="case-evidence-title">
    <div class="attachments-heading">
      <h4 id="case-evidence-title">证据附件</h4>
      <button type="button" class="pf-btn-ghost refresh-btn" :disabled="busy" @click="refresh">
        <svg class="pf-btn-icon" viewBox="0 0 16 16" fill="none" aria-hidden="true">
          <path d="M13.2 8A5.2 5.2 0 1 1 11.7 4.35M13.2 2.8v2.7h-2.7" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
        <span>刷新附件</span>
      </button>
    </div>
    <p v-if="notice" class="pf-notice" :class="{ 'pf-notice--error': notice.error }" :role="notice.error ? 'alert' : 'status'">
      {{ notice.text }}
    </p>
    <p v-if="operationName === 'preview'" class="pf-muted" role="status">正在加载图片…</p>
    <form v-if="entries !== null" class="upload-form" @submit.prevent="upload">
      <div class="upload-controls">
        <label for="case-evidence-file" class="pf-sr-only">选择证据文件</label>
        <input
          id="case-evidence-file"
          ref="fileInput"
          type="file"
          accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
          :aria-invalid="Boolean(fileError) || undefined"
          :aria-describedby="file ? 'case-evidence-help case-evidence-selection' : 'case-evidence-help'"
          :disabled="busy"
          @change="selectFile"
        >
        <button type="submit" class="upload-submit" :disabled="busy || !file || Boolean(fileError)">
          {{ operationName === 'upload' ? '正在上传…' : '上传附件' }}
        </button>
      </div>
      <div class="upload-footnote">
        <p v-if="file" id="case-evidence-selection" class="file-selection" :class="fileError ? 'pf-field-error' : 'pf-muted'" role="status">
          {{ file.name }} · <span class="pf-mono">{{ sizeLabel(file.size) }}</span> {{ fileError }}
        </p>
        <p id="case-evidence-help" class="pf-muted">PDF、PNG 或 JPEG · 最大 10 MiB</p>
      </div>
      <div v-if="operationName === 'upload'" class="upload-progress">
        <progress v-if="uploadProgress !== 100" max="100" :value="uploadProgress ?? undefined" aria-label="附件上传进度" />
        <span v-if="uploadProgress !== null && uploadProgress < 100" class="pf-mono progress-pct" aria-hidden="true">{{ uploadProgress }}%</span>
        <p class="pf-muted" role="status">{{ uploadProgress === 100 ? '文件已发送，正在等待服务器确认…' : '正在传输文件…' }}</p>
      </div>
    </form>
    <p v-if="entries === null && busy" class="pf-muted" role="status">正在加载附件…</p>
    <p v-else-if="unsupported" class="pf-muted" role="status">本部署未启用附件。</p>
    <p v-else-if="entries?.length === 0" class="pf-muted">暂无附件。</p>
    <p v-if="statusError" class="pf-field-error" role="alert">无法获取识别进度，请刷新附件。</p>
    <ul v-if="entries?.length" class="attachment-list">
      <li v-for="entry in entries" :id="'attachment-' + entry.id" :key="entry.id" tabindex="-1">
        <div class="attachment-row">
          <div class="file-details">
            <span class="file-type-pill pf-mono">{{ fileTypeTag(entry.contentType) }}</span>
            <div class="file-info">
              <span class="file-name">{{ entry.filename }}</span>
              <span class="file-meta pf-muted">
                <code class="pf-mono evidence-short-id">
                  <span aria-hidden="true">{{ entry.id.slice(0, 8) }}</span>
                  <span class="pf-sr-only">证据编号 {{ entry.id }}</span>
                </code>
                <span aria-hidden="true">·</span>
                <span class="pf-mono">{{ sizeLabel(entry.sizeBytes) }}</span>
                <span aria-hidden="true">·</span>
                <span>{{ entry.uploadedBy }}</span>
                <span v-if="states.has(entry.id)" :class="{ 'pf-field-error': states.get(entry.id) === 'FAILED' }">
                  {{ labels[states.get(entry.id)] }}
                </span>
              </span>
            </div>
          </div>
          <div class="attachment-actions">
            <button
              v-if="imageTypes.includes(entry.contentType)"
              type="button"
              class="pf-btn-ghost row-btn"
              :aria-expanded="preview?.id === entry.id"
              :aria-label="`${preview?.id === entry.id ? '关闭预览' : '预览'} ${entry.filename}`"
              :disabled="busy"
              @click="togglePreview(entry)"
            >
              {{ preview?.id === entry.id ? '关闭预览' : '预览' }}
            </button>
            <button type="button" class="pf-btn-ghost row-btn" :aria-label="`下载 ${entry.filename}`" :disabled="busy" @click="download(entry)">
              下载
            </button>
          </div>
        </div>
        <div v-if="preview?.id === entry.id" class="preview-frame">
          <img
            class="evidence-preview"
            :src="preview.url"
            :alt="`证据图片：${entry.filename}`"
            @error="previewFailed"
          >
        </div>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.attachments {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--pf-space-3);
  padding-top: var(--pf-space-4);
  border-top: 1px solid var(--pf-divider-subtle);
}

.attachments-heading,
.attachment-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-3);
}

.attachment-row {
  flex-wrap: wrap;
}

.attachments-heading h4 {
  font-size: var(--pf-text-md);
  font-weight: 600;
  color: var(--pf-text-primary);
}

.refresh-btn {
  min-height: 1.875rem;
  padding: 0.25rem 0.6rem;
  font-size: var(--pf-text-xs);
}

.upload-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 0.35rem;
  padding: 0.55rem var(--pf-space-3);
  border-radius: var(--pf-radius-sm);
  background: var(--pf-bg-subtle);
}

.upload-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--pf-space-2) var(--pf-space-3);
}

.upload-controls input[type='file'] {
  flex: 1 1 14rem;
  min-width: 0;
}

.upload-submit {
  flex-shrink: 0;
  min-height: 2rem;
  padding: 0.32rem 0.75rem;
  font-size: var(--pf-text-xs);
}

.upload-footnote {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 0.25rem var(--pf-space-3);
}

.file-selection {
  overflow-wrap: anywhere;
}

.upload-progress {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 0.35rem 0.65rem;
  margin-top: 0.2rem;
}

.upload-progress progress {
  width: min(100%, 16rem);
  accent-color: var(--pf-accent);
}

.progress-pct {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
}

.upload-progress p {
  flex-basis: 100%;
}

.attachment-list {
  list-style: none;
  padding: 0;
  margin: 0;
}

.attachment-list li {
  padding: 0.65rem 0;
  border-bottom: 1px solid var(--pf-divider-subtle);
}

.attachment-list li:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.file-details {
  flex: 1 1 14rem;
  min-width: 0;
  display: grid;
  grid-template-columns: 2.75rem minmax(0, 1fr);
  align-items: start;
  gap: var(--pf-space-2);
}

.file-info {
  min-width: 0;
  display: grid;
  gap: 0.2rem;
  overflow-wrap: anywhere;
}

.file-type-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 2.75rem;
  margin-top: 0.1rem;
  padding: 0.08rem 0.25rem;
  border: 1px solid var(--pf-divider-strong);
  border-radius: var(--pf-radius-xs);
  background: var(--pf-bg-subtle);
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
  font-weight: 600;
  line-height: 1.3;
}

.file-name {
  color: var(--pf-text-primary);
  font-size: var(--pf-text-sm);
  font-weight: 500;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.file-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem;
}

.evidence-short-id {
  color: var(--pf-text-secondary);
  font-size: var(--pf-text-xs);
}

.attachment-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: var(--pf-space-1);
  flex-shrink: 0;
  margin-left: auto;
}

.row-btn {
  min-height: 2rem;
  padding: 0.25rem 0.65rem;
  font-size: var(--pf-text-xs);
}

.preview-frame {
  margin-top: var(--pf-space-3);
  padding: var(--pf-space-2);
  border: 1px solid var(--pf-divider-subtle);
  border-radius: var(--pf-radius-sm);
  background: var(--pf-bg-subtle);
}

.evidence-preview {
  display: block;
  max-width: 100%;
  max-height: 24rem;
  margin: 0 auto;
  object-fit: contain;
  border-radius: var(--pf-radius-xs);
}

@media (max-width: 36rem) {
  .refresh-btn {
    min-height: 2.375rem;
    padding: 0.35rem 0.65rem;
  }

  .upload-form {
    padding: 0.5rem 0.65rem;
    gap: 0.3rem;
  }

  .upload-controls {
    gap: 0.45rem;
  }

  .upload-submit {
    min-height: 2.375rem;
  }

  .attachment-row {
    gap: var(--pf-space-2);
  }

  .attachment-actions {
    width: 100%;
    justify-content: flex-start;
    padding-left: calc(2.75rem + var(--pf-space-2));
    margin-left: 0;
  }

  .row-btn {
    min-height: 2.375rem;
    padding: 0.35rem 0.75rem;
  }
}
</style>
