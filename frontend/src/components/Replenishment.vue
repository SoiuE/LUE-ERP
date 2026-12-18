<template>
  <el-button :disabled="!warehouseId" @click="open=true">BH 补货</el-button>
  <el-dialog v-model="open" title="备货箱 → 日常主位" width="min(1080px,96vw)" append-to-body @open="load">
    <div class="toolbar">
      <el-input v-model="keyword" clearable placeholder="按货号、名称或箱码筛选" style="max-width:320px"/>
      <el-button @click="load" :disabled="busy">刷新</el-button>
      <span>按日常存量从低到高显示前 500 箱，可在库存页先选货品</span>
    </div>
    <el-table :data="filtered" v-loading="busy" max-height="50vh" empty-text="暂无符合条件的备货箱">
      <el-table-column label="货品" min-width="140"><template #default="{row}">{{row.goodsCode}}<br>{{row.goodsName}}</template></el-table-column>
      <el-table-column label="来源箱" min-width="185"><template #default="{row}"><b>{{row.sourceCode}}</b><br><small>{{row.sourceLocationPath}}</small></template></el-table-column>
      <el-table-column prop="heldQty" label="已拣占用" width="95"/>
      <el-table-column prop="freeQty" label="可补" width="85"/>
      <el-table-column label="同名日常位" min-width="185"><template #default="{row}">{{row.targetCode||'未建同名主位'}}<br><small>{{row.targetLocationPath}}</small></template></el-table-column>
      <el-table-column prop="dailyQty" label="日常存量" width="95"/>
      <el-table-column label="剩余容量" width="95"><template #default="{row}">{{row.targetCode ? row.room??'未设上限' : '—'}}</template></el-table-column>
      <el-table-column v-if="manage" width="85" fixed="right"><template #default="{row}">
        <el-button link type="primary" :disabled="!limit(row)||busy" @click="select(row)">补货</el-button>
      </template></el-table-column>
    </el-table>
    <el-dialog v-model="confirming" title="确认实际搬货" append-to-body width="min(460px,94vw)" :close-on-click-modal="false">
      <template v-if="selected">
        <p>{{selected.sourceCode}} → {{selected.targetCode}} · 最多 {{limit(selected)}} 件</p>
        <el-form label-width="95px">
          <el-form-item label="实放数量"><el-input-number v-model="qty" :precision="4" :min="0" :max="limit(selected)"/></el-form-item>
          <el-form-item label="来源箱扫码"><el-input v-model.trim="sourceScan" placeholder="可选，输入后核对箱码"/></el-form-item>
          <el-form-item label="主位扫码"><el-input v-model.trim="targetScan" placeholder="可选，输入后核对主位"/></el-form-item>
        </el-form>
      </template>
      <template #footer><el-button type="primary" :loading="busy" :disabled="!qty" @click="submit">已搬到主位，确认记账</el-button></template>
    </el-dialog>
  </el-dialog>
</template>
<script setup lang="ts">
import {ref,computed,watch} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
const props=defineProps<{warehouseId?:number,goodsId?:number,manage:boolean}>()
const emit=defineEmits(['changed'])
const open=ref(false), confirming=ref(false), busy=ref(false), rows=ref<any[]>([]), selected=ref<any>()
const keyword=ref(''), sourceScan=ref(''), targetScan=ref(''), qty=ref(0)
const filtered=computed(()=>rows.value.filter(r=>[r.goodsCode,r.goodsName,r.sourceCode].join(' ').toLowerCase().includes(keyword.value.trim().toLowerCase())))
function limit(r:any){return r.targetLocationId?Math.max(0,Math.min(Number(r.freeQty),Number(r.room??r.freeQty))):0}
watch(()=>[props.warehouseId,props.goodsId],()=>{open.value=confirming.value=false;rows.value=[]})
async function load(){
  busy.value=true
  rows.value=[]
  try{
    const query='?warehouseId='+props.warehouseId+(props.goodsId?'&goodsId='+props.goodsId:'')
    rows.value=(await api<{items:any[]}>('/api/goods-procurement/replenishment'+query)).items
  }catch(e){ElMessage.error(e instanceof Error?e.message:'读取失败')}finally{busy.value=false}
}
let key=''
function select(row:any){
  key='bh-'+Date.now()+'-'+Math.random().toString(36).slice(2)
  selected.value=row
  qty.value=limit(row)
  sourceScan.value=targetScan.value=''
  confirming.value=true
}
async function submit(){
  if(busy.value||!qty.value)return
  busy.value=true
  const {goodsId,sourceLocationId,targetLocationId,sourceCode,targetCode}=selected.value
  try{
    await api('/api/goods-procurement/moves',{method:'POST',body:JSON.stringify({
      warehouseId:props.warehouseId,goodsId,sourceLocationId,targetLocationId,sourceCode,targetCode,
      quantity:qty.value,sourceScan:sourceScan.value,targetScan:targetScan.value,purpose:'BH_RC',idempotencyKey:key
    })})
    confirming.value=false
    ElMessage.success('补货已记账')
    emit('changed')
    await load()
  }catch(e){ElMessage.error(e instanceof Error?e.message:'补货失败')}finally{busy.value=false}
}
</script>
<style scoped>.toolbar{display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin-bottom:12px}small,.toolbar span{color:var(--el-text-color-secondary)}</style>
