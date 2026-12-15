<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { downloadEvidence } from './caseApi.js'

const props = defineProps({
  entry: { type: Object, required: true },
  caseId: { type: String, required: true },
  credential: { type: [String, Object], required: true },
})
const target = ref(null)
const dialog = ref(null)
const url = ref('')
const failed = ref(false)
const zoomed = ref(false)
const request = new AbortController()
let observer
let showWhenReady = false
defineExpose({
  open() {
    if (url.value) dialog.value.showModal()
    else {
      showWhenReady = true
      if (failed.value) load()
    }
  },
})

async function load() {
  observer?.disconnect()
  failed.value = false
  const { file, contentType, id } = props.entry
  try {
    const blob = file || await downloadEvidence(props.credential, props.caseId, id, request.signal)
    if (request.signal.aborted) return
    if (!blob.size || (!file && blob.type !== 'application/octet-stream' && blob.type !== contentType)) {
      failed.value = true
      return
    }
    url.value = URL.createObjectURL(blob.slice(0, blob.size, contentType))
    if (showWhenReady) dialog.value.showModal()
  } catch {
    failed.value = true
  } finally {
    showWhenReady = false
  }
}

function release() {
  if (url.value) URL.revokeObjectURL(url.value)
  url.value = ''
}

onMounted(() => {
  observer = new IntersectionObserver(entries => {
    if (entries.some(item => item.isIntersecting)) load()
  })
  observer.observe(target.value)
})
onUnmounted(() => {
  request.abort()
  observer?.disconnect()
  release()
})
</script>

<template>
  <button ref="target" type="button" class="thumb" :disabled="!url && !failed"
    :aria-label="(failed ? '重试预览 ' : '预览 ') + entry.filename"
    @click="failed ? load() : dialog.showModal()">
    <img v-if="url" :src="url" alt="" @error="release(); failed = true">
    <span v-else>{{ failed ? '重载' : '…' }}</span>
  </button>
  <dialog ref="dialog" :aria-label="'证据图片：' + entry.filename" @click.self="dialog.close()" @close="zoomed = false">
    <div>
      <button type="button" @click="zoomed = !zoomed">{{ zoomed ? '适应窗口' : '原始尺寸' }}</button>
      <button type="button" autofocus @click="dialog.close()">关闭预览</button>
    </div>
    <img v-if="url" :src="url" :alt="entry.filename" :class="{ zoomed }">
  </dialog>
</template>

<style scoped>
.thumb { width: 36px; height: 36px; padding: 0; overflow: hidden; font: var(--type-caption); }
.thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
dialog { border: 0; padding: 12px; border-radius: 4px; background: var(--sheet); }
dialog div { position: sticky; top: 0; left: 0; display: flex; justify-content: flex-end; gap: 8px; margin-bottom: 8px; }
dialog img.zoomed { max-width: none; max-height: none; }
dialog img { display: block; max-width: 85vw; max-height: 75vh; object-fit: contain; }
</style>
