<template>
  <el-dialog v-model="visible" title="货号释放核查" append-to-body width="min(1050px,96vw)" top="5vh" :close-on-click-modal="false">
    <div v-loading="busy" style="min-height:130px">
      <el-button :disabled="busy" @click="load">重新核查</el-button>
      <template v-if="data">
        <strong style="margin-left:14px">{{data.code}} · {{data.name}} · 淘汰单 #{{data.id}}</strong>
        <el-alert style="margin:14px 0" :closable="false" :type="data.blocks.length||pending?'warning':'info'"
          :title="'待处理 '+data.blocks.length+' 项 · 店铺映射待核 '+pending+' / '+data.shops.length+' 条'"
          description="仅供复核，当前不释放货号。请在速卖通逐店核对实际下架状态，ERP 不会操作平台。"/>
        <p v-if="data.nextCode">同名主位 <b>{{data.displayCode}}</b>　下一代货号预览 <b>{{data.nextCode}}</b>　平台示例 A-{{data.nextCode}}-1Roll</p>
        <el-table :data="data.blocks" max-height="270" empty-text="未发现账内阻塞项，仍需核对各店状态">
          <el-table-column prop="kind" label="核查项目" width="130"/>
          <el-table-column prop="ref" label="位置 / 单据 / 编码" min-width="210"/>
          <el-table-column prop="detail" label="待处理原因" min-width="300"/>
        </el-table>
        <h3>逐店下架确认</h3>
        <el-table :data="data.shops" max-height="270" empty-text="未找到关联店铺映射，请核对历史平台链接">
          <el-table-column prop="shop" label="店铺" min-width="120"/>
          <el-table-column label="平台 SKU / 内部 SKU" min-width="190"><template #default="{row}">{{row.platformSku}}<br>{{row.internalSku}}</template></el-table-column>
          <el-table-column label="核查状态" min-width="155"><template #default="{row}">{{Number(row.enabled)?'ERP 映射仍启用':Number(row.checked)?'已人工确认下架':'待人工核对平台'}}</template></el-table-column>
          <el-table-column prop="note" label="最近说明" min-width="145"/>
          <el-table-column label="操作" width="147"><template #default="{row}">
            <el-button link type="primary" :disabled="busy||!!Number(row.enabled)" @click="record(row)">{{Number(row.checked)?'撤销确认':'登记已下架'}}</el-button>
          </template></el-table-column>
        </el-table>
        <el-collapse><el-collapse-item title="最近 100 条核查记录（含已失效确认）">
          <el-table :data="data.history" max-height="240">
            <el-table-column prop="checkedAt" label="时间" width="178"/>
            <el-table-column prop="shopId" label="店铺 ID" width="90"/>
            <el-table-column prop="platformSku" label="平台 SKU"/>
            <el-table-column label="操作" width="105"><template #default="{row}">{{Number(row.confirmed)?'确认下架':'撤销确认'}}</template></el-table-column>
            <el-table-column prop="operatorId" label="操作人 ID" width="100"/>
            <el-table-column prop="note" label="凭证 / 原因"/>
          </el-table>
        </el-collapse-item></el-collapse>
      </template>
    </div>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import {api} from '../api'
const visible=ref(false),busy=ref(false),data=ref<any>(),id=ref(0)
const path=computed(()=>'/api/warehouse-exceptions/retire/'+id.value)
const pending=computed(()=>data.value.shops.filter((s:any)=>Number(s.enabled)||!Number(s.checked)).length)
async function load(){
  busy.value=true
  data.value=undefined
  try{data.value=await api(path.value)}
  catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function show(value:number){
  if(busy.value)return
  id.value=value
  visible.value=true
  void load()
}
defineExpose({show})
async function record(row:any){
  const confirmed=!Number(row.checked),url=path.value
  let note=''
  try{
    note=(await ElMessageBox.prompt(row.shop+' · '+row.platformSku,
      confirmed?'已在平台核实下架，请填写核查凭证':'撤销确认，请填写原因',
      {inputPattern:/^.{1,500}$/,inputErrorMessage:'请输入 1 至 500 字'})).value.trim()
  }catch{return}
  if(!note||url!==path.value||busy.value)return
  busy.value=true
  try{
    await api(url,{method:'POST',body:JSON.stringify({mapping:row.id,revision:row.revision,lastCheck:row.lastCheck,confirmed,note})})
    ElMessage.success('核查记录已保存')
  }catch(e){ElMessage.error((e as Error).message)}
  finally{await load()}
}
</script>
