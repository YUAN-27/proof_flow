<script setup>
defineOptions({ name: 'WorkspaceIcon' })
defineProps({ name: { type: String, required: true } })
const paths = {
  sidebar: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z M9 4v16',
  'sidebar-open': 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0M15 15l6 6',
  add: 'M12 5v14M5 12h14',
  events: 'M3 5h18v14H3z M3 13h5l2 3h4l2-3h5',
  evidence: 'M9 13l7-7a3 3 0 1 1 4 4L10 20a5 5 0 0 1-7-7L14 2',
  activity: 'M3 12a9 9 0 1 0 3-7L3 8m0-5v5h5m4 0v5l3 2',
  ai: 'M10 4Q10 13 2 13Q10 13 10 22Q10 13 18 13Q10 13 10 4ZM19 2v6m-3-3h6',
  theme: 'M21 12a9 9 0 1 0-18 0 9 9 0 1 0 18 0M12 3v18M15 5v14m3-11v8',
  back: 'M20 12H4m6-6-6 6 6 6',
  refresh: 'M20 10a8 8 0 1 0 0 5M20 4v6h-6',
  close: 'M6 6l12 12M6 18 18 6',
}
</script>

<template>
  <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <rect v-if="name === 'sidebar-open'" x="3.5" y="4.5" width="5.5" height="15" rx="1.2" fill="currentColor" stroke="none" />
    <path :d="paths[name]" />
  </svg>
</template>
