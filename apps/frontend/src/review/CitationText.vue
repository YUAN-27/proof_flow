<script setup>
defineProps({
  source: { type: Object, required: true },
  claim: { type: String, required: true },
})
const formatter = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' })
</script>

<template>
  <section>
    <h5>报告结论 · v{{ source.reportVersion }}</h5>
    <p>{{ claim }}</p>
    <h5>识别文本 · 证据版本 {{ source.version }}</h5>
    <strong>{{ source.filename }}</strong>
    <time :datetime="source.extractedAt">{{ formatter.format(new Date(source.extractedAt)) }} 提取</time>
    <p class="extraction" tabindex="0">{{ source.text }}</p>
    <small>此处展示报告引用版本的完整识别文本。若有疑问，请核对附件原件。</small>
  </section>
</template>

<style scoped>
section { padding: 20px; overflow-wrap: anywhere; }
h5 { margin: 0 0 4px; color: var(--text-secondary); font: var(--type-nav); }
p { margin: 0; white-space: pre-wrap; }
p + h5 { margin-top: 20px; }
strong { display: block; font: var(--type-component); }
time, small { display: block; color: var(--text-tertiary); font: var(--type-caption); }
.extraction { margin: 12px 0; padding: 12px; background: var(--paper); border-radius: var(--radius);
  max-height: 36dvh; overflow: auto; }
</style>
