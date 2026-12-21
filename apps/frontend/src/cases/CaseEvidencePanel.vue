<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import EvidenceImage from './EvidenceImage.vue'
import { downloadEvidence, listEvidence, listExtractions, readLatestExtraction, uploadEvidence } from './caseApi.js'
import { imageTypes, maxDescriptionLength, maxFileBytes, uploadErrorMessages, validateFile } from './evidenceRules.js'
import { startExtractionPolling } from './extractionPoll.js'
import { runUploadQueue } from './uploadQueue.js'

const props = defineProps({
  disabled: Boolean,
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})

const types = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp', pdf: 'application/pdf' }

function extension(name) {
  return name.includes('.') ? name.split('.').pop().toLowerCase() : ''
}

function rowStatus(row) {
  if (!row.file) return row.uploadedBy
  if (row.error) return '未上传'
  if (row.progress === null) return '待上传'
  return row.progress === 100 ? '等待确认' : '上传中'
}
const requests = new AbortController()
const entries = ref(null)
const unsupported = ref(false)
const queue = ref([])
const picker = ref(null)
const replacing = ref(null)
const dragDepth = ref(0)
let nextId = 0
const operationName = ref('')
const busy = computed(() => Boolean(operationName.value))
const isUploading = computed(() => operationName.value === 'upload')
const errorCount = computed(() => queue.value.filter(row => row.error).length)
const hasError = computed(() => errorCount.value > 0)
const hasPending = computed(() => queue.value.length > 0)
const ready = computed(() => queue.value.filter(row => !row.error && row.progress === null))
const emit = defineEmits(['extractions', 'uploaded'])
const previews = new Map()
const states = ref(new Map())
const statusError = ref(false)
const extractionDialog = ref(null)
const extractionTarget = ref(null)
const extractionData = ref(null)
const extractionError = ref('')
const extractionLoading = ref(false)
let extractionAbort = null
const extractionDate = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' })
const labels = {
  QUEUED: '等待识别', RUNNING: '正在识别', SUCCEEDED: '已提取文字', FAILED: '无法自动识别，请核对原件',
}

async function openExtraction(entry) {
  extractionAbort?.abort()
  extractionAbort = new AbortController()
  extractionTarget.value = entry
  extractionData.value = null
  extractionError.value = ''
  extractionLoading.value = true
  extractionDialog.value?.showModal()
  try {
    const result = await readLatestExtraction(props.credential, props.caseId, entry.id, extractionAbort.signal)
    if (extractionAbort.signal.aborted) return
    extractionData.value = result
  } catch (error) {
    if (extractionAbort.signal.aborted) return
    extractionError.value = error.status === 404
      ? '暂未找到该附件的识别文本，请核对原件。'
      : '无法加载识别文本，请稍后重试。'
  } finally {
    if (!extractionAbort.signal.aborted) extractionLoading.value = false
  }
}

function closeExtraction() {
  extractionAbort?.abort()
  extractionAbort = null
  extractionTarget.value = null
  extractionData.value = null
  extractionError.value = ''
  extractionLoading.value = false
}

watch(entries, (records, _, onCleanup) => {
  const controller = new AbortController()
  onCleanup(() => controller.abort())
  statusError.value = false
  if (!records?.length) {
    states.value = new Map()
    emit('extractions', [])
    return
  }

  startExtractionPolling({
    signal: controller.signal,
    read: signal => listExtractions(props.credential, props.caseId, signal),
    onUpdate: results => {
      states.value = new Map(results.map(item => [item.evidenceId, item.state]))
      emit('extractions', results)
    },
    onUnavailable: () => {
      statusError.value = true
    },
  })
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
  if (previews.has(id)) {
    previews.get(id).open()
  } else {
    await download(entry)
  }
}

defineExpose({ inspect, isUploading, hasError, hasPending })

const notice = ref(null)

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
        return
      }
      const message = uploadErrorMessages[error.status] || '附件请求失败，请检查连接后重试。'
      notice.value = { text: message, error: true }
      if (error.status === 401) {
        entries.value = null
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
  })
}

function add(files, replace = null) {
  if (props.disabled || entries.value === null) return
  const rows = Array.from(files, file => ({
    key: ++nextId, file, filename: file.name, sizeBytes: file.size,
    contentType: file.type || types[extension(file.name)],
    description: replace?.description || '',
    error: validateFile(file), progress: null,
  }))
  if (!rows.length) return
  const index = queue.value.indexOf(replace)
  if (index >= 0) queue.value.splice(index, 1, ...rows)
  else queue.value.push(...rows)
  notice.value = null
}

function selectFile(event) {
  add(event.target.files, replacing.value)
  replacing.value = null
  event.target.value = ''
}

function paste(event) {
  const data = event.clipboardData
  const files = data?.files?.length ? data.files : Array.from(data?.items || [])
    .filter(item => item.kind === 'file').map(item => item.getAsFile()).filter(Boolean)
  if (!files.length || event.defaultPrevented || props.disabled || entries.value === null ||
      event.target.closest?.('input:not([type=file]),textarea,[contenteditable],dialog')) return
  event.preventDefault()
  const now = new Date()
  const pad = n => String(n).padStart(2, '0')
  const stamp = now.getFullYear() + pad(now.getMonth() + 1) + pad(now.getDate()) + '-' +
    pad(now.getHours()) + pad(now.getMinutes()) + pad(now.getSeconds())
  const names = { 'image/png': 'png', 'image/jpeg': 'jpg', 'image/webp': 'webp', 'application/pdf': 'pdf' }
  add(Array.from(files, (file, i) => {
    const ext = names[file.type || types[extension(file.name)]]
    if (!ext || (/\./.test(file.name) && !/\.(png|jpe?g|webp|pdf)$/i.test(file.name))) return file
    const prefix = ext === 'pdf' ? 'attachment' : 'screenshot'
    return new File([file], prefix + '-' + stamp + '-' + (nextId + i + 1) + '.' + ext, { type: file.type })
  }))
  notice.value = { text: '已从剪贴板添加' + (files[0].type.startsWith('image/') ? '截图' : '文件') + '，请核对后上传。' }
}

function drop(event) {
  dragDepth.value = 0
  add(event.dataTransfer.files)
}

function remove(row) {
  notice.value = null
  queue.value = queue.value.filter(item => item !== row)
}

function retry(row) {
  if (validateFile(row.file) || row.replace) {
    replacing.value = row
    picker.value.click()
  } else {
    upload([row])
  }
}

async function upload(rows = ready.value) {
  if (busy.value || props.disabled || entries.value === null || !rows.length) return
  await run('upload', async signal => {
    const count = await runUploadQueue(rows, {
      signal,
      send: (row, onProgress) => uploadEvidence(props.credential, props.caseId, row.file, signal, onProgress, row.description),
      onUploaded: (created, row) => {
        entries.value = [...entries.value, created]
        emit('uploaded', created.id)
        remove(row)
      },
    })
    if (count) notice.value = { text: '已上传 ' + count + ' 个附件。' }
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

function sizeLabel(bytes) {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`
}

onMounted(() => {
  document.addEventListener('paste', paste)
  refresh()
})
onUnmounted(() => {
  extractionAbort?.abort()
  requests.abort()
  document.removeEventListener('paste', paste)
})
</script>

<template>
  <section class="attachments workspace-type" aria-labelledby="case-evidence-title">
    <div class="attachments-heading">
      <h4 id="case-evidence-title" tabindex="-1">证据附件</h4>
      <button type="button" :disabled="busy" @click="refresh">刷新附件</button>
    </div>
    <p v-if="statusError" role="alert">无法获取识别进度，请刷新附件。</p>
    <p v-if="notice" :class="{ failure: notice.error }" :role="notice.error ? 'alert' : 'status'">
      {{ notice.text }}
    </p>
    <form v-if="entries !== null" @submit.prevent="upload()">
      <label class="drop" :class="{ hovering: dragDepth > 0 }"
        @dragenter.prevent="dragDepth++" @dragover.prevent @dragleave.prevent="dragDepth = Math.max(0, dragDepth - 1)"
        @drop.prevent="drop">
        <input id="case-evidence-file" ref="picker" type="file" multiple :disabled="disabled"
          accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
          aria-label="选择证据文件" aria-describedby="case-evidence-help"
          @change="selectFile" @cancel="replacing = null">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <path d="M4 15v5h16v-5M12 16V4m-6 6 6-6 6 6"/>
        </svg>
        <span><strong>选择证据文件</strong> 或拖到这里</span>
        <span class="muted">支持多选 · Ctrl / ⌘ + V 粘贴截图</span>
      </label>
      <p id="case-evidence-help" class="muted">PDF、PNG 或 JPEG，每个文件不超过 10 MiB，可一次选择多个文件并逐项填写描述。</p>
      <ul v-if="queue.length || entries.length" aria-label="附件列表">
        <li v-for="row in [...queue, ...entries]" :key="row.id ?? 'local-' + row.key" :class="{ invalid: row.error }"
          :id="row.id ? 'attachment-' + row.id : undefined" tabindex="-1">
          <EvidenceImage v-if="imageTypes.includes(row.contentType) && row.sizeBytes <= maxFileBytes"
            :ref="el => el ? previews.set(row.id, el) : previews.delete(row.id)" :entry="row" :credential="credential" :case-id="caseId" />
          <span v-else class="format">{{ (extension(row.filename) || 'FILE').slice(0, 4).toUpperCase() }}</span>
          <div class="info">
            <span :title="row.filename">{{ row.filename }}</span>
            <small>{{ sizeLabel(row.sizeBytes) }} · {{ rowStatus(row) }}
              <span v-if="states.has(row.id)" :class="{ failure: states.get(row.id) === 'FAILED' }"> · {{ labels[states.get(row.id)] }}</span>
            </small>
          </div>
          <template v-if="row.file">
            <template v-if="row.progress !== null">
              <strong>{{ row.progress }}%</strong>
              <div class="progress" role="progressbar" aria-label="附件上传进度" :aria-valuenow="row.progress">
                <div :style="{ width: row.progress + '%' }"></div>
              </div>
            </template>
            <button v-else-if="row.error" type="button" :disabled="busy || disabled" @click="retry(row)">重试</button>
            <button type="button" :aria-label="'移除 ' + row.filename" :disabled="isUploading" @click="remove(row)">移除</button>
            <input v-model="row.description" class="description-input" type="text" :maxlength="maxDescriptionLength"
              :aria-label="row.filename + ' 的文件描述'" :disabled="isUploading || disabled"
              placeholder="添加文件描述（选填，例如：鼠标底部铭牌实拍）">
            <small v-if="row.error" role="alert" class="failure">{{ row.error }}</small>
          </template>
          <template v-else>
            <button v-if="states.get(row.id) === 'SUCCEEDED'" type="button" :aria-label="'查看 ' + row.filename + ' 的识别文本'"
              aria-haspopup="dialog" :disabled="busy" @click="openExtraction(row)">识别文本</button>
            <button type="button" :aria-label="'下载 ' + row.filename" :disabled="busy" @click="download(row)">下载</button>
            <p v-if="row.description" class="entry-description" :title="row.description">{{ row.description }}</p>
          </template>
        </li>
      </ul>
      <div v-if="queue.length" class="attachments-heading">
        <span role="status">{{ ready.length }} 个待传 · {{ errorCount }} 个异常</span>
        <button class="primary" type="submit" :disabled="busy || disabled || !ready.length">{{ isUploading ? '正在上传…' : '上传附件' }}</button>
      </div>
      <p v-else-if="!entries.length" class="muted">暂无附件。</p>
    </form>
    <p v-else-if="busy" class="muted" role="status">正在加载附件…</p>
    <p v-else-if="unsupported" class="muted">本部署未启用附件。</p>
    <button v-if="entries === null && queue.length" type="button" @click="queue = []">移除待传附件</button>
    <dialog ref="extractionDialog" class="extraction-dialog" aria-labelledby="evidence-ocr-heading" @close="closeExtraction">
      <div class="extraction-header">
        <h4 id="evidence-ocr-heading">OCR 识别文本</h4>
        <button type="button" autofocus @click="extractionDialog.close()">关闭</button>
      </div>
      <div v-if="extractionData" class="extraction-body reading">
        <strong>{{ extractionData.filename }}</strong>
        <small>证据版本 {{ extractionData.version }} · {{ extractionDate.format(new Date(extractionData.extractedAt)) }} 提取</small>
        <p class="extraction-text" tabindex="0">{{ extractionData.text }}</p>
      </div>
      <p v-else-if="extractionError" class="extraction-notice" role="alert">{{ extractionError }}</p>
      <p v-else-if="extractionLoading" class="extraction-notice" role="status">正在加载识别文本…</p>
    </dialog>
  </section>
</template>

<style scoped>
.attachments, form { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; font: var(--type-list); }
.attachments-heading { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
h4, p { margin: 0; overflow-wrap: anywhere; }

.drop {
  display: grid;
  justify-items: center;
  gap: 4px;
  padding: 16px;
  border: 1px dashed var(--control);
  border-radius: 4px;
  position: relative;
  background: var(--paper);
}
.drop strong, svg { color: var(--text-accent); }
.drop:hover, .drop:focus-within, .hovering { background: var(--tint); border: 1px solid var(--accent); }
.drop input { position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer; }
ul { margin: 0; list-style: none; padding: 0; max-height: 340px; overflow-y: auto; }
li {
  position: relative;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
  padding: 8px 4px;
  border: 1px solid transparent;
  border-bottom-color: var(--rule);
}
li.invalid { border-color: var(--danger); background: var(--alert); }
li > button:not(.thumb) { padding: 4px; border-color: transparent; color: var(--text-accent); }
.info { min-width: 0; flex: 1; display: grid; grid-template-columns: minmax(0, 1fr); font: var(--type-file); }
.info > * { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.format { width: 36px; text-align: center; font: var(--type-code); display: grid; place-items: center; height: 36px; color: var(--text-accent); background: var(--tint); border-radius: 4px; }
.failure { flex-basis: 100%; color: var(--danger); }
.description-input {
  flex-basis: 100%;
  min-width: 0;
  margin-top: 4px;
  padding: 6px 8px;
  border: 1px solid var(--control);
  border-radius: 6px;
  background: var(--sheet);
  color: var(--text-primary);
  font: var(--type-list);
}
.description-input::placeholder { color: var(--text-placeholder); }
.entry-description {
  flex-basis: 100%;
  margin: 2px 0 0;
  color: var(--text-secondary);
  font: var(--type-caption);
  overflow-wrap: anywhere;
}
.progress { position: absolute; inset: auto 0 0; background: var(--wash); }
.progress div { height: 4px; background: var(--accent); transition: width var(--speed) linear; }
.extraction-dialog { width: min(640px, calc(100vw - 32px)); max-height: 85dvh; overflow: auto; }
.extraction-header { position: sticky; top: 0; background: var(--sheet); display: flex; align-items: center;
  justify-content: space-between; padding: 12px 20px; border-bottom: 1px solid var(--rule); }
.extraction-body { padding: 20px; overflow-wrap: anywhere; }
.extraction-body strong { display: block; font: var(--type-component); }
.extraction-body small { display: block; color: var(--text-tertiary); font: var(--type-caption); margin-top: 2px; }
.extraction-text { margin: 12px 0 0; padding: 12px; background: var(--paper); border-radius: var(--radius);
  white-space: pre-wrap; max-height: 45dvh; overflow: auto; }
.extraction-notice { margin: 0; padding: 20px; font: var(--type-list); }
</style>
