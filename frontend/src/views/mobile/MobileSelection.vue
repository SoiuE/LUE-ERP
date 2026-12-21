<template>
  <SelectionView v-if="user" :user="user" mobile-entry />
</template>
<script setup lang="ts">
import { inject, type Ref } from 'vue'
import type { AuthUser } from '../../api'
import SelectionView from '../SelectionView.vue'
const user=inject<Ref<AuthUser|undefined>>('mobileAuthUser')
</script>
