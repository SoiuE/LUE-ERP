<template>
  <el-dialog v-model="visible" title="按货品生成销售 SKU" width="min(780px,96vw)" append-to-body :close-on-click-modal="false">
    <div v-if="item" v-loading="busy">
      <b>{{item.goodsCode}} · {{item.goodsName}}</b>
      <p>选择已有规格可扩展到新店。首次保存后店铺前缀固定，停用后仍保留。</p>
      <el-form label-position="top" inline>
        <el-form-item label="规格后缀">
          <el-select v-model="suffix" filterable allow-create default-first-option placeholder="输入如 2Rolls 后回车" style="width:215px" @change="useSpec">
            <el-option v-for="s in specs" :key="s.suffix" :label="s.suffix" :value="s.suffix"/>
          </el-select>
        </el-form-item>
        <el-form-item :label="'每件扣货量（'+item.unit+'）'"><el-input-number v-model="units" :disabled="existing" :min="0.0001" :precision="4" controls-position="right"/></el-form-item>
        <el-form-item label="订单模式"><el-radio-group v-model="mode"><el-radio-button value="JIT">JIT</el-radio-button><el-radio-button value="WAREHOUSE">仓发</el-radio-button></el-radio-group></el-form-item>
      </el-form>
      <p>内部 SKU　<strong>{{suffix?item.goodsCode+'-'+suffix.toUpperCase():'请填写规格'}}</strong></p>
      <el-table :data="shops" max-height="330" empty-text="没有启用的店铺">
        <el-table-column label="选择" width="62"><template #default="{row}"><el-checkbox v-model="row.selected"/></template></el-table-column>
        <el-table-column label="店铺" prop="name" min-width="130"/>
        <el-table-column label="前缀" width="115"><template #default="{row}"><el-input v-model.trim="row.prefix" maxlength="16" :disabled="row.fixed||!row.selected" placeholder="如 A"/></template></el-table-column>
        <el-table-column label="平台 SKU 预览" min-width="215"><template #default="{row}">{{row.selected&&row.prefix&&suffix?[row.prefix.toUpperCase(),item.goodsCode,suffix].join('-'):'—'}}</template></el-table-column>
      </el-table>
      <p>仅在 ERP 建立 SKU、组成和店铺映射。库存、平台草稿和已发布链接保持不变。</p>
    </div>
    <template #footer><el-button @click="visible=false" :disabled="busy">取消</el-button><el-button type="primary" :disabled="!selected.length||!suffix||!units" :loading="busy" @click="save">确认生成</el-button></template>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
type Item={id:number;goodsCode:string;goodsName:string;unit:string}
type Shop={id:number;name:string;prefix:string;fixed:boolean;selected:boolean}
type Spec={suffix:string;units:number}
const visible=ref(false),busy=ref(false),item=ref<Item>(),shops=ref<Shop[]>([]),specs=ref<Spec[]>([])
const suffix=ref(''),units=ref(1),mode=ref('JIT')
const selected=computed(()=>shops.value.filter(s=>s.selected))
const existing=computed(()=>specs.value.some(s=>s.suffix===suffix.value))
function useSpec(){units.value=Number(specs.value.find(s=>s.suffix===suffix.value)?.units??1)}
async function open(row:Item){
  if(busy.value)return
  busy.value=true
  try{
    const data=await api<{shops:Shop[];specs:Spec[]}>('/api/warehouse-goods/'+row.id+'/sales-specs')
    shops.value=data.shops.map(s=>({...s,fixed:!!s.prefix,selected:false}))
    specs.value=data.specs
    item.value=row
    suffix.value=''
    mode.value='JIT'
    units.value=1
    visible.value=true
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function save(){
  if(busy.value||!item.value)return
  if(!/^[a-zA-Z0-9]{1,32}$/.test(suffix.value)||selected.value.some(s=>!s.prefix||!/^[A-Za-z][a-zA-Z0-9]{0,15}$/.test(s.prefix)))return ElMessage.warning('请核对规格和所选店铺前缀，前缀需以字母开头')
  busy.value=true
  try{
    const body={shops:selected.value.map(({id,prefix})=>({id,prefix})),suffix:suffix.value,units:units.value,mode:mode.value}
    const result=await api<{internalSku:string}>('/api/warehouse-goods/'+item.value.id+'/sales-specs',{method:'POST',body:JSON.stringify(body)})
    visible.value=false
    ElMessage.success(result.internalSku+' 已关联所选店铺')
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
defineExpose({open})
</script>
