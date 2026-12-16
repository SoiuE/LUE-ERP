<template>
  <el-drawer v-model="open" append-to-body destroy-on-close :size="large?'100%':'min(560px, 100%)'"
    :title="title">
    <template #header="{titleId}">
      <h2 :id="titleId">{{ title }}</h2>
      <el-button @click="large=!large">{{ large?'还原':'放大' }}</el-button>
    </template>
    <el-descriptions border :column="1" label-width="138px">
      <el-descriptions-item v-for="(value,label) in fields" :key="label" :label="String(label)">
        <span>{{ value===null || value===undefined || value==='' ? '—' : value }}</span>
      </el-descriptions-item>
    </el-descriptions>
  </el-drawer>
</template>
<script setup lang="ts">
import {ref} from 'vue'
const open=ref(false), large=ref(false), title=ref('')
const fields=ref<Record<string,unknown>>({})
function show(name:string, data:Record<string,unknown>){
  title.value=name
  fields.value=data
  large.value=false
  open.value=true
}
defineExpose({show})
</script>
<style scoped>
h2{margin:0 auto 0 0;font-size:20px;color:#1e293b}
span{overflow-wrap:anywhere;white-space:pre-wrap;font-size:16px}
</style>
