<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { RegistryPanel, matchesCitation } from '../ui/registry.js'
import { readCitationText } from '../runs/investigationApi.js'

const props = defineProps({
  selection: { type: Object, required: true },
  report: { type: Object, required: true },
  credential: { type: [String, Object], required: true },
  caseId: { type: String, required: true },
})
defineEmits(['close'])
const dialog = ref(null)
const source = ref(null)
const error = ref('')
const stale = ref(false)
const request = new AbortController()

async function load() {
  error.value = ''
  const { credential, caseId, report, selection } = props
  try {
    const result = await readCitationText(credential, caseId, report, selection.citation, request.signal)
    if (request.signal.aborted) return
    if (matchesCitation(result, caseId, report, selection.citation)) source.value = result
    else error.value = '识别文本与报告引文不匹配，已停止展示。'
  } catch (cause) {
    if (request.signal.aborted) return
    if (cause.status === 409) {
      stale.value = true
      error.value = '报告版本已变化，请重新加载报告后再核对。'
    } else if (cause.status === 404) error.value = '未找到这版识别文本，请核对原件。'
    else error.value = '无法加载识别文本，请重试或核对原件。'
  }
}
onMounted(() => {
  dialog.value.showModal()
  load()
})
onUnmounted(() => request.abort())
</script>

<template>
  <dialog ref="dialog" aria-labelledby="citation-heading" @close="$emit('close', stale, dialog.returnValue === 'reload')" @keydown.esc.stop>
    <header>
      <h4 id="citation-heading">引文核对</h4>
      <button type="button" autofocus @click="dialog.close()">关闭</button>
    </header>
    <RegistryPanel v-if="source" kind="citation" :data="{ source, claim: selection.claim }" />
    <div v-else-if="error" class="notice">
      <p role="alert">{{ error }}</p>
      <button v-if="stale" type="button" @click="dialog.close('reload')">重新加载报告</button>
      <button v-else type="button" @click="load">重试</button>
    </div>
    <p v-else class="notice" role="status">正在加载引用版本…</p>
  </dialog>
</template>

<style scoped>
dialog { width: 640px; max-height: 85dvh; overflow: auto; }
header { position: sticky; top: 0; background: var(--sheet); display: flex; align-items: center;
  justify-content: space-between; padding: 12px 20px; border-bottom: 1px solid var(--rule); }
h4 { margin: 0; font: var(--type-component); }
.notice { margin: 0; padding: 20px; font: var(--type-list); }
</style>
