<template>
  <el-button @click="open=true">历史编码预览</el-button>
  <el-dialog v-model="open" title="历史货品编码试算" width="min(860px,96vw)" append-to-body>
    <p>仅列出本页未发号的货品。勾选同一品类，按货品 ID 顺序试算。不会占号或改变平台 SKU。</p>
    <el-select v-model="category" placeholder="选择目标品类" style="width:240px">
      <el-option v-for="c in categories.filter(x=>x.enabled)" :key="c.id" :value="c.id" :label="c.code+' · '+c.name"/>
    </el-select>
    <el-button type="primary" :disabled="!category||!selected.length" :loading="busy" @click="preview">试算 {{selected.length}} 款</el-button>
    <el-table :data="legacy" max-height="420" empty-text="本页没有待转换货品" @selection-change="choose">
      <el-table-column type="selection" width="45"/>
      <el-table-column prop="goodsCode" label="当前编码" min-width="130"/>
      <el-table-column prop="goodsName" label="货品名称" min-width="220"/>
      <el-table-column label="状态" width="80"><template #default="{row}">{{row.status==='ACTIVE'?'启用':'停用'}}</template></el-table-column>
      <el-table-column label="预计新编码" min-width="140"><template #default="{row}"><b>{{result[row.id]||'—'}}</b></template></el-table-column>
    </el-table>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
type Good={id:number;categoryId?:number}
const props=defineProps<{items:Good[];categories:{id:number;code:string;enabled:number|boolean;name:string}[]}>()
const legacy=computed(()=>props.items.filter(x=>!x.categoryId))
const open=ref(false),busy=ref(false),category=ref<number>(),selected=ref<number[]>([]),result=ref<Record<number,string>>({})
function choose(rows:Good[]){selected.value=rows.map(r=>r.id)}
const params=computed(()=>'?categoryId='+category.value+'&ids='+selected.value.join(','))
watch([params,open,legacy],()=>result.value={})
async function preview(){
  const query=params.value
  busy.value=true
  result.value={}
  try{
    const data=await api<{items:{id:number;proposed:string}[]}>('/api/warehouse-goods/code-preview'+query)
    if(params.value===query)result.value=Object.fromEntries(data.items.map(i=>[i.id,i.proposed]))
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
