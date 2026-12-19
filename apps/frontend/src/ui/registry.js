import { h } from 'vue'
import InvestigationRunsPanel from '../runs/InvestigationRunsPanel.vue'
import InvestigationReviewPanel from '../review/InvestigationReviewPanel.vue'
import InvestigationTrace from '../review/InvestigationTrace.vue'
import CitationText from '../review/CitationText.vue'
import { runStatusLabels, runErrorLabels } from '../runs/investigationApi.js'
import { reviewStatusLabels } from '../review/reviewApi.js'

// Only render local component references. Data never supplies a tag, slot or event.
const text = value => typeof value === 'string' && value.length > 0
const uuid = value => text(value) && /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(value)
const version = value => Number.isSafeInteger(value) && value > 0
const date = value => text(value) && Number.isFinite(Date.parse(value))
const optional = check => value => value === undefined || check(value)
const list = check => value => Array.isArray(value) && value.every(check)
const known = labels => value => text(value) && Object.hasOwn(labels, value)
function record(fields) {
  return value => value !== null && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).every(key => Object.hasOwn(fields, key))
    && Object.entries(fields).every(([key, check]) => check(value[key]))
}

const citation = record({ evidenceId: uuid, version })
const source = record({
  caseId: uuid, runId: uuid, reportVersion: version, evidenceId: uuid, version,
  filename: text, extractedAt: date, text: value => text(value) && !!value.trim(),
})
export function matchesCitation(value, caseId, report, ref) {
  return source(value) && value.caseId === caseId && value.runId === report.runId &&
    value.reportVersion === report.version && value.evidenceId === ref.evidenceId && value.version === ref.version
}
const count = n => Number.isSafeInteger(n) && n >= 0
const trace = record({
  planner: value => ['RULES', 'MODEL'].includes(value),
  caseVersion: version, evidenceSetVersion: count, evidenceCount: count,
  reads: items => Array.isArray(items) && items.length <= 6 && items.every(citation),
})
function validTrace(value) {
  return trace(value) && value.reads.length <= value.evidenceCount &&
    new Set(value.reads.map(item => item.evidenceId)).size === value.reads.length
}
const run = record({
  id: uuid, caseId: uuid, createdAt: date, status: known(runStatusLabels),
  evidenceSetVersion: count, progress: optional(validTrace),
  errorCode: optional(known(runErrorLabels)),
})
export const validRuns = list(item => run(item) && (item.status === 'FAILED') === Boolean(item.errorCode)
  && (!item.progress || (item.status === 'RUNNING' && item.progress.evidenceSetVersion === item.evidenceSetVersion)))
// A page of runs must belong to the case the operator is reading.
export const validRunsFor = (caseId, items) => validRuns(items) && items.every(item => item.caseId === caseId)
const claim = record({
  text,
  citations: items => list(citation)(items) && items.length > 0
    && new Set(items.map(item => item.evidenceId + ':' + item.version)).size === items.length,
})
const report = record({
  runId: uuid, version, claims: list(claim),
  trace: optional(validTrace),
  gaps: list(record({ id: text, description: text })),
  actions: list(record({ type: value => value === 'request_evidence', gapId: text, description: text })),
})
const review = record({
  runId: uuid, version, reportVersion: version, status: known(reviewStatusLabels),
  reviewedAt: optional(date), reviewedBy: optional(text), note: optional(text),
})
function validReport(value) {
  if (!report(value)) return false
  if (value.trace) {
    const versions = new Map(value.trace.reads.map(item => [item.evidenceId, item.version]))
    if (value.claims.some(claim => claim.citations.some(ref => versions.get(ref.evidenceId) !== ref.version))) return false
  }
  const gaps = new Set(value.gaps.map(gap => gap.id))
  return gaps.size === value.gaps.length && value.actions.every(action => gaps.has(action.gapId))
}

export const validDecision = record({ report: validReport, review })

const registry = new Map([
  ['citation', {
    component: CitationText, typography: 'reading',
    validate: record({ source, claim: text }),
  }],
  ['progress', {
    component: InvestigationTrace, typography: 'workspace-type',
    validate: record({ progress: validTrace }),
  }],
  ['runs', {
    component: InvestigationRunsPanel, typography: 'workspace-type',
    validate: record({ runs: value => value === null || validRuns(value) }),
  }],
  ['report', {
    component: InvestigationReviewPanel, typography: 'reading',
    validate: record({
      report: value => value === null || validReport(value),
      review: value => value === null || review(value),
    }),
  }],
])

export const RegistryPanel = {
  name: 'RegistryPanel',
  inheritAttrs: false,
  emits: ['select', 'inspect', 'cite'],
  props: { selectedId: String, kind: String, data: Object, loading: Boolean, error: String },
  setup(props, { emit }) {
    return () => {
      const entry = registry.get(props.kind)
      if (!entry?.validate(props.data)) {
        return h('p', { role: 'alert' }, '返回的数据不符合展示规范，请刷新后重试。')
      }
      const actions = props.kind === 'runs'
        ? { selectedId: props.selectedId, onSelect: id => emit('select', id) }
        : { onInspect: id => emit('inspect', id), onCite: selection => emit('cite', selection) }
      return h(entry.component, {
        ...props.data, ...actions, class: entry.typography, loading: props.loading, error: props.error,
      })
    }
  },
}
