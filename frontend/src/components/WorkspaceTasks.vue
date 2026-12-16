<template>
  <section v-if="visible.length" class="tasks">
    <header><h2>我的待办</h2><span>{{ loading?'更新中…':updated+' 更新' }}</span>
      <el-button size="small" :loading="loading" @click="refresh">刷新</el-button></header>
    <div class="work-list">
      <router-link v-for="item in visible" :key="item.key"
        :to="{path:item.source==='documents'?'/fulfillment':'/purchases',query:{task:item.key}}">
        <span>{{ item.label }}</span>
        <strong>{{ loading?'…':counts[item.key]??'读取失败' }}</strong>
        <small>{{ item.source==='documents'?'全部履约单':item.source==='stock'?'最近 500 条库存记录':'最近 200 张采购单' }}　→</small>
      </router-link>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import { api,type AuthUser } from '../api'
import { allowedTasks,workCounts } from '../utils/workspace'
const props=defineProps<{user?:AuthUser}>()
const visible=computed(()=>allowedTasks(props.user?.permissions??[]))
const counts=ref<Record<string,number|null>>({})
const updated=ref(''),loading=ref(false)
let version=0
async function refresh(){
  const request=++version
  loading.value=true
  const result=await workCounts(props.user?.permissions??[],path=>api(path))
  if(request!==version) return
  counts.value=result
  updated.value=new Date().toLocaleTimeString('zh-CN')
  loading.value=false
}
watch(visible,refresh,{immediate:true})
</script>

<style scoped>
.tasks{margin:20px 0}
header{display:flex;align-items:center;gap:14px;margin-bottom:12px}
h2{font-size:19px;margin:0 auto 0 0}
header span,small{color:#64748b;font-size:13px}
.work-list{display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(180px,1fr))}
.work-list a{display:grid;gap:8px;background:white;color:#334155;text-decoration:none;padding:16px;border:1px solid #e2e8f0;border-radius:12px}
.work-list a:hover{border-color:#6366f1}
strong{font-size:26px;color:#4338ca}
</style>
