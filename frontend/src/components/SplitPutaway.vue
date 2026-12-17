<template>
  <el-button link type="primary" @click="show">分箱上架</el-button>
  <el-dialog v-model="open" append-to-body width="min(800px,96vw)" title="分箱上架" :close-on-click-modal="false">
    <h3>{{ row.goodsCode }} · {{ row.goodsName }}　来源 {{ row.locationCode }}</h3>
    <p>待上架 {{ row.pendingPutawayQty }}　已预留 {{ reserved }}　未分配 {{ free }}</p>
    <el-alert title="按同名主位、同款备货箱、空备货箱分配。整箱放好后扫码或手动确认。取消只释放预留，货品仍待上架。" :closable="false"/>
    <div style="margin:14px 0">
      <el-button type="primary" :disabled="busy || free<=0 || !ready" @click="allocate">自动分配剩余数量</el-button>
      <el-button :disabled="busy" @click="show">刷新任务</el-button>
    </div>
    <el-table :data="items" v-loading="busy" empty-text="暂无未完成任务">
      <el-table-column prop="code" label="目标库位" min-width="125"/>
      <el-table-column prop="address" label="实际位置" min-width="130"/>
      <el-table-column prop="quantity" label="实放量" width="85"/>
      <el-table-column label="扫描库位码后回车" min-width="160">
        <template #default="{row:r}">
          <el-input v-model="r.scan" :disabled="busy" placeholder="扫码确认" @keyup.enter="finish(r,'scan')"/>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{row:r}">
          <el-button link type="primary" :disabled="busy" @click="finish(r,'manual')">确认</el-button>
          <el-button link type="warning" :disabled="busy" @click="finish(r,'cancel')">取消任务</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p v-if="ready && free>0">如容量不足，请补充库位容量，或在采购作业中手动上架未分配的货品。</p>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
type Line={id:number;quantity:number;code:string;scan?:string}
const props=defineProps<{warehouseId:number;row:Record<string,unknown>}>()
const emit=defineEmits<{changed:[]}>()
const items=ref<Line[]>([]),open=ref(false),busy=ref(false),ready=ref(false)
const reserved=computed(()=>Number(items.value.reduce((sum,x)=>sum+Number(x.quantity),0).toFixed(4)))
const free=computed(()=>Number((Number(props.row.pendingPutawayQty)-reserved.value).toFixed(4)))
const path='/api/goods-procurement/split'
const source=()=>({warehouseId:props.warehouseId,goodsId:Number(props.row.warehouseGoodsId),sourceLocationId:Number(props.row.locationId)})
async function run(work:()=>Promise<void>){
  if(busy.value)return
  busy.value=true
  try{await work()}catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function show(){
  open.value=true
  ready.value=false
  items.value=[]
  const x=source()
  return run(async()=>{
    items.value=(await api<{items:Line[]}>(path+'?warehouseId='+x.warehouseId+'&goodsId='+x.goodsId+'&sourceLocationId='+x.sourceLocationId)).items
    ready.value=true
  })
}
let requestKey=''
function allocate(){
  return run(async()=>{
    requestKey ||= crypto.randomUUID()
    items.value=(await api<{items:Line[]}>(path,{method:'POST',body:JSON.stringify({...source(),idempotencyKey:requestKey})})).items
    requestKey=''
    ElMessage.success('已预留目标箱，请按实际放置情况确认')
  })
}
async function finish(line:Line,method:'manual'|'scan'|'cancel'){
  const cancel=method==='cancel'
  if(method!=='scan'){
    try{await ElMessageBox.confirm((cancel?'释放预留':'确认已放入')+' '+line.code+' × '+line.quantity+'？','分箱上架')}catch{return}
  }
  return run(async()=>{
    await api(path+'/'+line.id+'/'+(cancel?'cancel':'confirm'),{method:'POST',body:JSON.stringify({manual:method==='manual',scan:line.scan})})
    items.value=items.value.filter(x=>x.id!==line.id)
    ElMessage.success(cancel?'已释放预留':'已确认上架')
    if(!items.value.length)open.value=false
    emit('changed')
  })
}
</script>
