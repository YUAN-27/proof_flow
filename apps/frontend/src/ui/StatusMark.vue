<script setup>
// Circle’s status pie and check, ported to Vue. See THIRD_PARTY.md.
defineProps({ status: { type: String, required: true } })
</script>

<template>
  <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
    <path v-if="status === 'CLOSED' || status === 'SUCCEEDED'" fill="var(--positive)" fill-rule="evenodd"
      d="M7 0C3.13401 0 0 3.13401 0 7C0 10.866 3.13401 14 7 14C10.866 14 14 10.866 14 7C14 3.13401 10.866 0 7 0ZM11.101 5.10104C11.433 4.76909 11.433 4.23091 11.101 3.89896C10.7691 3.56701 10.2309 3.56701 9.89896 3.89896L5.5 8.29792L4.10104 6.89896C3.7691 6.56701 3.2309 6.56701 2.89896 6.89896C2.56701 7.2309 2.56701 7.7691 2.89896 8.10104L4.89896 10.101C5.2309 10.433 5.7691 10.433 6.10104 10.101L11.101 5.10104Z" />
    <template v-else>
      <rect x="1" y="1" width="12" height="12" rx="6" stroke="currentColor" stroke-width="1.5" />
      <path v-if="['IN_REVIEW', 'RUNNING'].includes(status)" fill="var(--working)"
        d="M3.5 3.5V0A3.5 3.5 0 0 1 3.5 7Z" transform="translate(3.5,3.5)" />
      <path v-if="status === 'FAILED'" stroke="var(--danger)" d="m5 5 4 4m-4 0 4-4" />
    </template>
  </svg>
</template>
