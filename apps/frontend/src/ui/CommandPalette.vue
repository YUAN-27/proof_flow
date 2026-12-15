<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import Icon from './Icon.vue'

const props = defineProps({ commands: { type: Array, required: true } })
const emit = defineEmits(['toggle-sidebar'])
const dialog = ref(null)
const query = ref('')
const index = ref(0)
const results = computed(() => props.commands.filter(item => item.label.includes(query.value.trim())))
watch(results, () => { index.value = 0 })

function open() {
  query.value = ''
  index.value = 0
  dialog.value.showModal()
}
defineExpose({ open })

function choose(item) {
  if (!item) return
  dialog.value.close()
  item.run()
}

function move(delta) {
  const n = results.value.length
  if (!n) return
  index.value = (index.value + delta + n) % n
  nextTick(() => dialog.value.querySelector('[aria-selected=true]')?.scrollIntoView({ block: 'nearest' }))
}

// Adapted from Circle's command palette and sidebar shortcuts.
function shortcut(event) {
  if (!(event.metaKey || event.ctrlKey) || event.repeat || event.isComposing) return
  if (!dialog.value.open && document.querySelector('dialog[open]')) return
  if (event.key.toLowerCase() === 'k') {
    event.preventDefault()
    if (dialog.value.open) dialog.value.close()
    else open()
  } else if (event.key.toLowerCase() === 'b' && !dialog.value.open) {
    event.preventDefault()
    emit('toggle-sidebar')
  }
}
onMounted(() => window.addEventListener('keydown', shortcut))
onUnmounted(() => window.removeEventListener('keydown', shortcut))
</script>

<template>
  <dialog ref="dialog" class="workspace-type" aria-label="命令面板" @click.self="dialog.close()">
    <div class="row">
      <Icon name="search" />
      <input v-model="query" autofocus role="combobox" aria-label="搜索命令" aria-controls="commands"
        aria-expanded="true" :aria-activedescendant="results.length ? 'cmd-' + index : undefined"
        placeholder="搜索命令…" @keydown.down.prevent="move(1)" @keydown.up.prevent="move(-1)"
        @keydown.enter="!$event.isComposing && choose(results[index])">
      <button class="ghost" @click="dialog.close()">Esc</button>
    </div>
    <ul id="commands" role="listbox" aria-label="可用命令">
      <li v-for="(item, i) in results" :id="'cmd-' + i" :key="item.label" role="option"
        class="row" :aria-selected="index === i" @pointermove="index = i" @click="choose(item)">
        <Icon :name="item.icon" />{{ item.label }}
      </li>
    </ul>
    <p v-if="!results.length">没有匹配的命令</p>
  </dialog>
</template>

<style scoped>
dialog { width: 480px; }
div { padding: 10px 16px; border-bottom: 1px solid var(--rule); }
input { border: none; outline: none; }
ul { list-style: none; padding: 6px; max-height: 55dvh; overflow: auto; }
li, p { font: var(--type-nav); padding: 8px 12px; border-radius: var(--radius); cursor: pointer; }
li[aria-selected=true] { background: var(--tint); color: var(--text-accent); }
</style>
