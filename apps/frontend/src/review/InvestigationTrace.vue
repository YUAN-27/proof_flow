<script setup>
import { computed } from 'vue'

const props = defineProps({
  report: { type: Object, default: null },
  progress: { type: Object, default: null },
})
defineEmits(['inspect'])
const trace = computed(() => props.progress ?? props.report.trace)
const steps = computed(() => trace.value.reads.map(read => {
  const claims = []
  props.report?.claims.forEach((claim, index) => {
    if (claim.citations.some(ref => ref.evidenceId === read.evidenceId && ref.version === read.version)) {
      claims.push(index + 1)
    }
  })
  return { ...read, claims }
}))
</script>

<template>
  <details class="workspace-type" :open="!!progress">
    <summary>
      {{ progress ? '调查进度' : '调查过程' }}
      <span aria-live="polite">{{ trace.planner === 'MODEL' ? '模型规划' : '规则规划' }} · 已读 {{ steps.length }}/{{ trace.evidenceCount }} 份</span>
    </summary>
    <ol aria-label="调查步骤">
      <li>读取工单 <code>v{{ trace.caseVersion }}</code></li>
      <li>获取证据清单 <code>v{{ trace.evidenceSetVersion }}</code> · 共 {{ trace.evidenceCount }} 份</li>
      <li v-for="(step, index) in steps" :key="step.evidenceId">
        <button class="ghost" type="button" :title="step.evidenceId" @click="$emit('inspect', step.evidenceId)">
          第 {{ index + 1 }} 次读取 · <code>{{ step.evidenceId.slice(0, 8) }} v{{ step.version }}</code>
        </button>
        <span v-if="report">{{ step.claims.length ? '用于结论 ' + step.claims.join('、') : '未引用' }}</span>
      </li>
      <li v-if="progress" class="active">调查进行中，读取记录将自动更新。</li>
      <li v-else-if="steps.length < trace.evidenceCount" class="remaining">
        还有 {{ trace.evidenceCount - steps.length }} 份未读取，请人工核对。
      </li>
      <li v-if="report">完成引文核验 · {{ report.claims.length }} 条结论 · {{ report.gaps.length }} 项缺口</li>
    </ol>
  </details>
</template>

<style scoped>
details { margin-top: 12px; border-block: 1px solid var(--rule); font: var(--type-list); }
summary { padding: 12px 0; cursor: pointer; font: var(--type-nav); }
span { display: inline-block; margin-inline-start: 8px; color: var(--text-secondary); font: var(--type-caption); }
ol { list-style: none; margin: 4px 0 16px 4px; padding: 0; }
li { position: relative; padding: 0 0 12px 16px; }
li:last-child { padding-bottom: 0; }
li:not(:last-child)::after { content: ''; position: absolute; left: 0; top: 12px; bottom: -4px; border-left: 1px solid var(--rule); }
li::before { content: ''; position: absolute; left: -4px; top: 6px; width: 8px; height: 8px; border-radius: 50%; background: var(--accent); }
li:last-child::before { background: var(--positive); }
li.active::before { background: var(--working); }
.remaining::before { background: var(--signal); }
button { padding: 0; color: var(--text-accent); font: inherit; text-align: left; }
code { font: var(--type-code); }
</style>
