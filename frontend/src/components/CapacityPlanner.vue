<template>
  <el-button :disabled="!warehouseId" @click="open=true">容量与分箱</el-button>
  <el-dialog v-model="open" title="库位容量与分箱建议" width="min(880px,96vw)" append-to-body>
    <el-tabs v-model="tab">
      <el-tab-pane v-if="manage" label="批量设置容量" name="capacity">
        <p>勾选相同计量单位的库位，填写每个库位可容纳的货品数量。留空未设限的库位不参与自动推荐。</p>
        <el-input v-model="search" clearable placeholder="按货架或库位筛选" style="width:225px"/>
        <el-input-number v-model="capacity" :disabled="clear" :precision="4" :min="0.0001" controls-position="right"/>
        <el-checkbox v-model="clear">取消上限</el-checkbox>
        <el-button type="primary" :loading="busy" :disabled="!ids.length||(!clear&&!capacity)" @click="save">应用到 {{ids.length}} 个库位</el-button>
        <el-table :data="bins" max-height="390" @selection-change="choose" empty-text="没有匹配的启用库位">
          <el-table-column type="selection" width="50"/>
          <el-table-column label="库位编码" prop="locationCode"/>
          <el-table-column label="区域" prop="areaName"/>
          <el-table-column label="货架" prop="shelfCode"/>
          <el-table-column label="当前容量"><template #default="{row}">{{row.capacityQty??'未设置'}}</template></el-table-column>
        </el-table>
        <small>只显示库位接口已加载的启用记录，最多 1000 个。筛选后请重新勾选。</small>
      </el-tab-pane>
      <el-tab-pane label="分箱试算" name="preview">
        <p>按同名主位、同款备货箱、空备货箱的顺序推荐。仅供试算，不锁定库位、不修改库存。</p>
        <el-select v-model="good" filterable placeholder="搜索货品编码或名称" style="width:320px">
          <el-option v-for="g in goods.filter(x=>x.status==='ACTIVE')" :key="g.id" :value="g.id" :label="g.goodsCode+' · '+g.goodsName"/>
        </el-select>
        <el-input-number v-model="quantity" :min="0.0001" :precision="4" controls-position="right"/>
        {{goods.find(g=>g.id===good)?.unit}}
        <el-button type="primary" :loading="busy" :disabled="!good||!quantity" @click="preview">推荐库位</el-button>
        <template v-if="result">
          <el-table :data="result.lines" max-height="380" empty-text="暂无合适库位，请检查主位编码和备货区容量">
            <el-table-column label="用途"><template #default="{row}">{{['','同名主位','同款备货箱','空备货箱'][row.priority]}}</template></el-table-column>
            <el-table-column prop="code" label="库位编码"/>
            <el-table-column prop="free" label="剩余容量"/>
            <el-table-column prop="quantity" label="建议放入"/>
          </el-table>
          <el-alert :closable="false" :type="Number(result.remaining)?'warning':'success'" :title="Number(result.remaining)?'还有 '+result.remaining+' 未分配，请增设库位或人工处理':'全部数量均有建议位置'"/>
        </template>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import {api} from '../api'
type Bin={id:number;locationCode:string;shelfCode:string;status:string}
type Result={lines:{code:string;priority:number;free:number;quantity:number}[];remaining:number}
const props=defineProps<{manage:boolean;warehouseId?:number;locations:Bin[];goods:{id:number;goodsCode:string;goodsName:string;unit:string;status:string}[]}>()
const emit=defineEmits<{changed:[]}>()
const open=ref(false),tab=ref(props.manage?'capacity':'preview'),search=ref(''),ids=ref<number[]>([]),busy=ref(false)
const good=ref<number>(),quantity=ref<number>(),capacity=ref<number>(),clear=ref(false),result=ref<Result>()
const bins=computed(()=>props.locations.filter(l=>l.status==='ACTIVE'&&(l.locationCode+' '+l.shelfCode).toUpperCase().includes(search.value.trim().toUpperCase())))
function choose(list:Bin[]){ids.value=list.map(l=>l.id)}
const query=computed(()=>'?warehouseId='+props.warehouseId+'&goodsId='+good.value+'&quantity='+quantity.value)
watch([query,open,tab],()=>result.value=undefined)
watch(()=>props.warehouseId,()=>{open.value=false;ids.value=[]})
async function save(){
  const body=JSON.stringify({warehouseId:props.warehouseId,ids:ids.value,capacity:clear.value?null:capacity.value,clear:clear.value})
  try{await ElMessageBox.confirm('确认将 '+ids.value.length+' 个库位'+(clear.value?'取消容量限制':'的容量设为 '+capacity.value)+'？','批量变更')}catch{return}
  busy.value=true
  try{
    await api('/api/warehouse-locations/capacity',{method:'POST',body})
    ElMessage.success('已更新库位容量')
    open.value=false
    clear.value=false
    emit('changed')
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function preview(){
  const q=query.value
  busy.value=true
  result.value=undefined
  try{
    const data=await api<Result>('/api/warehouse-locations/placement-preview'+q)
    if(query.value===q)result.value=data
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
