<template>
  <GoodsProcurementView v-if="user" :user="user" mobile-create />
</template>
<script setup lang="ts">
import { inject, type Ref } from 'vue'
import type { AuthUser } from '../../api'
import GoodsProcurementView from '../GoodsProcurementView.vue'
const user=inject<Ref<AuthUser|undefined>>('mobileAuthUser')
</script>
