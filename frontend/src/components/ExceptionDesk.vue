<template>
  <el-button type="primary" :disabled="!warehouseId" @click="open=true">异常品处理</el-button>
  <el-dialog v-model="open" title="异常品处理" width="min(1150px,96vw)" top="5vh" @open="load">
    <div v-loading="busy">
      <el-radio-group v-model="mode" @change="reset">
        <el-radio-button value="CASE">待处理批次</el-radio-button>
        <el-radio-button value="BIN">库存隔离</el-radio-button>
        <el-radio-button value="ORDER">平台退回</el-radio-button>
        <el-radio-button value="SWAP">换货复验</el-radio-button><el-radio-button value="WRONG">供应商错发</el-radio-button><el-radio-button value="LOG">处理记录</el-radio-button>
      </el-radio-group>
      <el-button style="margin-left:12px" @click="load">刷新</el-button>
      <el-input v-model="query" clearable placeholder="筛选货品、库位、原单或批次" style="margin:14px 0"/>
      <el-table v-if="mode==='WRONG'" :data="wrongRows" height="50vh" stripe>
        <el-table-column prop="po" label="采购单" min-width="155"/>
        <el-table-column prop="supplier" label="供应商" min-width="110"/>
        <el-table-column prop="batch" label="到货批次" min-width="155"/>
        <el-table-column prop="product" label="原订货品" min-width="115"/>
        <el-table-column prop="description" label="异常说明" min-width="170"/>
        <el-table-column prop="code" label="暂存箱" min-width="115"/>
        <el-table-column prop="qty" label="件数" width="85"/>
        <el-table-column prop="replacements" label="补发收货单 × 件数 / 物流" min-width="210"/><el-table-column label="退供物流" min-width="160"><template #default="{row}">
          <span v-if="row.tracking">{{row.tracking}} · 已寄出</span>
          <el-button v-else-if="manage&&outbound" link type="primary" @click="sendBack(row)">登记整箱寄回</el-button>
          <span v-else>待寄回</span>
        </template></el-table-column>
      </el-table>
      <el-table v-else-if="mode==='LOG'" :data="history" height="50vh" stripe>
        <el-table-column prop="id" label="单据" width="75"/>
        <el-table-column prop="createdAt" label="时间" min-width="155"/>
        <el-table-column prop="product" label="货品" min-width="120"/>
        <el-table-column label="来源" min-width="190"><template #default="{row}">{{row.sourceCode}} · {{originNames[row.kind]}} #{{row.origin}}</template></el-table-column>
        <el-table-column label="去向" min-width="140"><template #default="{row}">{{names[row.zone]}} {{row.targetCode}}</template></el-table-column>
        <el-table-column prop="qty" label="数量"/>
        <el-table-column prop="remaining" label="待处理"/>
        <el-table-column prop="ref" label="处理单号" min-width="145"/>
        <el-table-column label="退供 / 换货物流" min-width="170"><template #default="{row}">
          {{row.tracking||'—'}} <span v-if="row.exchangeExpected">{{Number(row.remaining)>0?'待换货':'换货已收齐'}}</span>
        </template></el-table-column>
        <el-table-column prop="reason" label="原因" min-width="150"/>
        <el-table-column prop="operatorId" label="操作人 ID" width="95"/>
      </el-table>
      <template v-else>
        <p v-if="mode==='SWAP'">仅列出已寄出且等待换货的批次。合格件转 DS，残次件转 CC，请分次确认。按原退供成本回补，不增加采购已收量。错发补货请回原采购单办理。</p>
        <p v-else>{{mode==='ORDER'?'按原履约出库单及平台 SKU 退回，按货品件数计入待检库存。':mode==='BIN'?'选择已收货或在库的货品，填写本次需要隔离的数量。':'可分批处理。质检合格先转待上架区，再从库存分布进行分箱。'}}</p>
        <el-table :data="sources" height="26vh" highlight-current-row @row-click="choose">
          <el-table-column prop="origin" label="来源 ID" width="90"/>
          <el-table-column prop="product" label="货品编码" min-width="140"/>
          <el-table-column prop="name" label="名称" min-width="130"/>
          <el-table-column label="状态"><template #default="{row}">{{names[row.stage]}}</template></el-table-column>
          <el-table-column prop="code" :label="mode==='SWAP'?'来源 / 退货单 / 寄出物流':'库位或原单 / SKU'" min-width="195"/>
          <el-table-column prop="qty" label="可处理量" width="115"/>
          <el-table-column v-if="canAct" width="76"><template #default><el-button link type="primary">选择</el-button></template></el-table-column>
        </el-table>
        <el-form v-if="src && canAct" label-position="top" :disabled="busy">
          <h3>{{src.product}} · {{src.code}} · #{{src.origin}}</h3>
          <div class="grid">
            <el-form-item label="处理去向"><el-select v-model="zone"><el-option v-for="z in options" :key="z" :value="z" :label="names[z]"/></el-select></el-form-item>
            <el-form-item label="实物件数"><el-input-number v-model="qty" :min="0.0001" :precision="4" :max="Number(src.qty)"/></el-form-item>
            <el-form-item v-if="!exit" label="推荐位置（可调整）">
              <el-select v-model="target" filterable placeholder="无可用位置">
                <el-option v-for="b in bins" :key="b.id" :value="b.id" :label="b.code+' · 余 '+Number(b.room)"/>
              </el-select>
            </el-form-item>
            <el-form-item v-if="!exit" label="扫码核对（可选）"><el-input v-model.trim="scan" placeholder="输入后须匹配目标"/></el-form-item>
            <el-form-item :label="zone==='SEND'?'退货单号':mode==='SWAP'?'换货到货单号':'来源或处理单号'"><el-input v-model.trim="reference" maxlength="120"/></el-form-item>
            <el-form-item v-if="zone==='SEND'||mode==='SWAP'" :label="zone==='SEND'?'寄出物流单号':'补发物流单号'">
              <el-input v-model.trim="tracking" maxlength="100"/>
            </el-form-item>
            <el-form-item v-if="zone==='SEND'" label="退供方式">
              <el-radio-group v-model="exchange"><el-radio-button :value="false">仅退货</el-radio-button><el-radio-button :value="true">退回换货</el-radio-button></el-radio-group>
            </el-form-item>
            <el-form-item label="原因及改位说明"><el-input v-model.trim="reason" maxlength="500"/></el-form-item>
          </div>
          <p v-if="!exit&&!target">请先在库位档案建立对应区域的库位并设置容量，或减少本次数量。隔离箱只放同一货品。</p>
          <el-button :type="exit?'danger':'primary'" :disabled="!zone||(!exit&&!target)||!qty||!reason||!reference||((zone==='SEND'||mode==='SWAP')&&!tracking)" @click="submit">{{exit?'确认出库':'确认已放置'}}</el-button>
        </el-form>
      </template>
    </div>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import {api} from '../api'
type Source={kind:string,origin:number,goods:number,product:string,stage:string,code:string,qty:number}
type Bin={id:number,code:string,zone:string,occupied:number|null,lastGoods:number|null,room:number}
type Data={wrong:Record<string,unknown>[],sources:Source[],targets:Bin[],routes:Record<string,string[]>,history:Record<string,unknown>[]}
const props=defineProps<{warehouseId?:number,manage:boolean,outbound:boolean,receive:boolean}>()
const emit=defineEmits(['changed'])
const names:Record<string,string>={SWAP:'待复验',GOODS:'可用',PENDING:'待上架',RETURN:'已发货',CC:'残次隔离',TG:'待退供应商',PT:'平台待检',TT:'淘汰隔离',DS:'合格待上架',SEND:'寄回供应商',SCRAP:'报废出库'}
const originNames:Record<string,string>={SWAP:'换货',RECEIPT:'采购收货',BIN:'库存',CASE:'批次',ORDER:'出库'}
const root='/api/warehouse-exceptions'
const data=ref<Data>(),open=ref(false),busy=ref(false),mode=ref('CASE'),query=ref(''),src=ref<Source>()
const tracking=ref(''),exchange=ref(false)
const canAct=computed(()=>props.manage&&(mode.value!=='SWAP'||props.receive))
const zone=ref(''),target=ref<number>(),qty=ref(1),reason=ref(''),reference=ref(''),scan=ref('')
const matches=(row:object)=>Object.values(row).join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
const sources=computed(()=>data.value?.sources.filter(s=>s.kind===mode.value&&matches(s))||[])
const wrongRows=computed(()=>data.value?.wrong.filter(matches)||[])
async function sendBack(row:any){
  let tracking=''
  try{
    tracking=(await ElMessageBox.prompt(row.batch+' · '+row.code+' 共 '+Number(row.qty)+' 件。寄出后释放整箱，原采购数量仍待收。','请核对实物并输入物流单号',{inputPattern:/\S/,inputErrorMessage:'请输入单号',confirmButtonText:'确认已寄出'})).value.trim()
  }catch{return}
  busy.value=true
  try{
    await api('/api/goods-procurement/wrong-deliveries/'+row.id+'/return',{method:'POST',body:JSON.stringify({tracking})})
    ElMessage.success('已登记并释放暂存箱');emit('changed');await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
const history=computed(()=>data.value?.history.filter(matches)||[])
const isExit=(z:string)=>['SEND','SCRAP'].includes(z)
const exit=computed(()=>isExit(zone.value))
const options=computed(()=>(data.value?.routes[src.value?.stage||'']||[]).filter(z=>!isExit(z)||props.outbound))
const bins=computed(()=>(data.value?.targets||[]).filter(b=>b.zone===zone.value&&Number(b.room)>=qty.value&&
  (zone.value==='DS'||b.occupied==null||(b.occupied===src.value?.goods&&b.lastGoods===src.value?.goods)))
  .sort((a,b)=>Number(b.occupied!=null)-Number(a.occupied!=null)))
watch(bins,()=>{target.value=bins.value[0]?.id;scan.value=''})
watch(target,()=>scan.value='')
watch(query,()=>src.value=undefined)
watch(()=>props.warehouseId,()=>{open.value=false;data.value=undefined})
let key=''
function reset(){src.value=undefined;query.value=''}
function choose(s:Source){
  if(!canAct.value)return
  src.value=s;zone.value=options.value[0]||'';qty.value=Math.min(1,Number(s.qty))
  reference.value='';reason.value='';scan.value='';tracking.value='';exchange.value=false
  key=Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-')
}
async function load(){
  reset();busy.value=true;data.value=undefined
  try{data.value=await api<Data>(root+'?warehouseId='+props.warehouseId)}
  catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function submit(){
  if(!src.value||busy.value)return
  const body=JSON.stringify({warehouseId:props.warehouseId,kind:src.value.kind,origin:src.value.origin,destination:zone.value,
    tracking:tracking.value,exchange:zone.value==='SEND'&&exchange.value,target:exit.value?null:target.value,quantity:qty.value,ref:reference.value,reason:reason.value,scan:scan.value,requestKey:key})
  const label=zone.value==='SEND'?(exchange.value?'退回换货':'仅退货')+' · '+tracking.value+' · 扣减库存和成本':exit.value?'将扣减库存和成本':bins.value.find(b=>b.id===target.value)?.code
  try{await ElMessageBox.confirm(src.value.product+' × '+qty.value+' → '+names[zone.value]+' · '+label+'，确认实物已处理？','核对处理单')}catch{return}
  busy.value=true
  try{
    const result=await api<{id:number}>(root,{method:'POST',body})
    ElMessage.success('已记账，处理单 #'+result.id)
    emit('changed');mode.value=mode.value==='SWAP'||(zone.value==='SEND'&&exchange.value)?'SWAP':'CASE';await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
<style scoped>
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:0 16px}
</style>
