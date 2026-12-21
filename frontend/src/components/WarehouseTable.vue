<template>
  <Teleport to="body" :disabled="!full">
    <section ref="card" class="table-card warehouse-grid" :class="{ expanded: full }"
      :style="{ '--thumb': preset.image+'px', '--pad': preset.padding+'px', '--text': settings.font+'px' }">
      <div class="grid-tools">
        <el-radio-group v-model="settings.mode" size="small" aria-label="表格密度">
          <el-radio-button v-for="(_, name) in modes" :key="name" :label="name">{{ name }}</el-radio-button>
        </el-radio-group>
        <select v-model.number="settings.size" aria-label="每页条数">
          <option :value="0">自动 · {{ size }} 条</option>
          <option v-for="n in [10,20,50,100]" :key="n" :value="n">{{ n }} 条/页</option>
        </select>
        <el-popover trigger="click" :width="240" placement="bottom-end">
          <template #reference><el-button size="small">表格设置</el-button></template>
          <div>字号 <el-input-number v-model="settings.font" :min="13" :max="20" size="small" :value-on-clear="15"/></div>
          <div style="max-height:45vh;overflow:auto;margin:10px 0">
            <div v-for="label in columns" :key="label">
              <el-checkbox :model-value="shown(label)" :disabled="locked(label)" @change="toggle(label)">{{ label }}</el-checkbox>
            </div>
          </div>
          <el-button size="small" @click="reset">恢复默认设置</el-button>
        </el-popover>
        <el-button size="small" @click="full = !full">{{ full ? '退出全屏' : '全屏' }}</el-button>
      </div>
      <el-table :row-key="expandedIds?'id':undefined" :expand-row-keys="expandedIds"
        @expand-change="onExpand" :key="revision" :data="rows" v-loading="loading" :empty-text="empty"
        :max-height="height" @header-dragend="resizeColumn">
        <slot :shown="shown" :width="columnWidth" :pin="pin"/>
      </el-table>
      <div class="master-pagination">
        <span>共 {{ count }} 条</span>
        <el-pagination :current-page="current" :page-size="size" :total="count" :pager-count="5"
          layout="prev, pager, next" @current-change="go"/>
      </div>
    </section>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

function onExpand(_row:unknown,rows:{id:number}[]){if(Array.isArray(rows))emit('expanded',rows.map(x=>x.id))}
const props = defineProps<{
  name:string; userId?:number; columns:string[]; identity:string
  expandedIds?:number[]; data:object[]; loading:boolean; empty:string; total?:number; page?:number
}>()
const emit = defineEmits<{ expanded:[ids:number[]]; paginate:[page:number, size:number] }>()
const modes = {
  紧凑:{ image:34, padding:3 }, 标准:{ image:56, padding:8 },
  舒适:{ image:64, padding:12 }, 大图:{ image:92, padding:8 }
}
function defaults(){
  return {mode:'标准' as keyof typeof modes, size:0, font:15, hidden:[] as string[], widths:{} as Record<string,number>}
}
const settings = ref(defaults())
const storageKey = computed(()=> 'warehouse-grid:v1:'+props.userId+':'+props.name)
const revision = ref(0)
function reset(){ settings.value=defaults(); revision.value++ }
watch(storageKey, key=>{
  reset()
  if (!props.userId) return
  try {
    const saved=JSON.parse(localStorage.getItem(key) || 'null')
    if (saved && Object.prototype.hasOwnProperty.call(modes,saved.mode) && [0,10,20,50,100].includes(saved.size)
      && saved.font>=13 && saved.font<=20 && Array.isArray(saved.hidden) && saved.widths) settings.value=saved
  } catch { /* Storage may be unavailable. */ }
},{immediate:true})
watch(settings, value=>{
  if (props.userId) {
    try { localStorage.setItem(storageKey.value,JSON.stringify(value)) } catch { /* Session only. */ }
  }
},{deep:true})
const preset=computed(()=>modes[settings.value.mode])
const full=ref(false), card=ref<HTMLElement>(), height=ref(480), pin=ref(false)
function locked(label:string){return label===props.identity || label==='操作'}
function shown(label:string){return locked(label) || !settings.value.hidden.includes(label)}
function toggle(label:string){
  const hidden=settings.value.hidden
  if(shown(label)) hidden.push(label)
  else hidden.splice(hidden.indexOf(label),1)
}
function resizeColumn(width:number,_old:number,column:{label:string}){
  settings.value.widths[column.label]=Math.max(65,Math.round(width))
}
function columnWidth(label:string, initial:number){
  const width=settings.value.widths[label] || initial
  return ['主图','参考图'].includes(label) ? Math.max(width,preset.value.image+26) : width
}
const count=computed(()=>props.total ?? props.data.length)
const localPage=ref(1)
const current=computed(()=>props.page ?? localPage.value)
const size=computed(()=>{
  const images=props.columns.some(c=>['主图','参考图'].includes(c) && shown(c))
  const line=Math.max(settings.value.font+10, images ? preset.value.image+4 : 32)
  return settings.value.size || Math.max(1,Math.min(100,Math.floor((height.value-52)/(line+2*preset.value.padding+1))))
})
const rows=computed(()=>props.total!==undefined ? props.data :
  props.data.slice((current.value-1)*size.value,current.value*size.value))
function go(page:number){
  if(props.total!==undefined) emit('paginate',page,size.value)
  else localPage.value=page
}
watch(size,(_n,old)=>go(Math.floor((current.value-1)*old/size.value)+1))
watch(()=>props.data,()=>{localPage.value=1})
let timer:number
function measure(){
  const element=card.value
  if(!element?.offsetWidth) return
  pin.value=element.clientWidth>=800
  const top=element.querySelector('.grid-tools')!.getBoundingClientRect().bottom
  height.value=Math.max(240,window.innerHeight-Math.max(0,top)-96)
}
function schedule(){window.clearTimeout(timer);timer=window.setTimeout(measure,150)}
function escape(event:KeyboardEvent){
  if(event.key==='Escape' && !document.querySelector('.el-overlay:not([style*="display: none"]),.reference-overlay')) full.value=false
}
const observer=new ResizeObserver(schedule)
watch(full,()=>nextTick(measure))
onMounted(()=>{
  measure()
  observer.observe(card.value!)
  window.addEventListener('resize',schedule)
  window.addEventListener('keydown',escape)
  if(props.total!==undefined) go(1)
})
onBeforeUnmount(()=>{
  observer.disconnect()
  window.clearTimeout(timer)
  window.removeEventListener('resize',schedule)
  window.removeEventListener('keydown',escape)
})
</script>

<style scoped>
.warehouse-grid.expanded{position:fixed;inset:0;z-index:1900;background:white;padding:16px;overflow:auto}
.grid-tools{display:flex;gap:8px;align-items:center;flex-wrap:wrap;padding:10px 12px}
.grid-tools select{border:1px solid #dcdfe6;color:#475569;background:white;border-radius:4px;padding:3px 6px}
.grid-tools .el-button{margin:0}
.warehouse-grid :deep(.el-table .cell){font-size:var(--text);line-height:1.45}
.warehouse-grid :deep(.el-table td.el-table__cell){padding-block:var(--pad)}
.warehouse-grid :deep(.el-table .reference-image){width:var(--thumb);height:var(--thumb);flex-basis:var(--thumb)}
.master-pagination{flex-wrap:wrap}
</style>
