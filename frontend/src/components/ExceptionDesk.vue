<template>
  <el-button type="primary" :disabled="!warehouseId" @click="open=true">异常品处理</el-button>
  <el-dialog v-model="open" title="异常品处理" width="min(1150px,96vw)" top="5vh" @open="load">
    <div v-loading="busy">
      <el-radio-group v-model="mode" @change="reset">
        <el-radio-button value="CASE">待处理批次</el-radio-button>
        <el-radio-button value="HOLD">预留单 ({{count}})</el-radio-button>
        <el-radio-button value="MOVES">改位记录</el-radio-button>
        <el-radio-button value="RETIRE">货品淘汰</el-radio-button>
        <el-radio-button value="BIN">库存隔离</el-radio-button>
        <el-radio-button value="ORDER">平台退回</el-radio-button>
        <el-radio-button value="SWAP">换货复验</el-radio-button><el-radio-button value="WRONG">供应商错发</el-radio-button><el-radio-button value="LOG">处理记录</el-radio-button>
      </el-radio-group>
      <el-button style="margin-left:12px" @click="load">刷新</el-button>
      <el-input v-model="query" clearable placeholder="筛选货品、库位、原单或批次" style="margin:14px 0"/>
      <template v-if="mode==='HOLD'">
        <p>预留期间独占目标箱，库存仍在原处。确认时重新核对来源和数量。需要分批放置时，请按每次实放量分别预留。</p>
        <el-checkbox v-model="showClosed">显示已完成和已取消</el-checkbox>
        <el-table :data="holds" height="46vh" stripe row-key="id">
          <el-table-column prop="id" label="预留单" width="76"/>
          <el-table-column label="来源" min-width="160"><template #default="{row}">{{originNames[row.kind]}} #{{row.origin}}<div>{{row.sourceCode}}</div></template></el-table-column>
          <el-table-column label="货品 / 件数" min-width="145"><template #default="{row}"><b>{{row.product}}</b> × {{Number(row.qty)}}</template></el-table-column>
          <el-table-column label="目标位置" min-width="145"><template #default="{row}">{{names[row.zone]}}<div><b>{{row.code}}</b></div></template></el-table-column>
          <el-table-column label="单号 / 原因" min-width="130"><template #default="{row}">{{row.ref}}<div>{{row.reason}}</div></template></el-table-column>
          <el-table-column label="状态" min-width="110"><template #default="{row}">{{row.status==='OPEN'?'待放置':row.status==='DONE'?'已记账 #'+row.documentId:'已取消'}}</template></el-table-column>
          <el-table-column v-if="manage" label="操作" width="265" fixed="right">
            <template #default="{row}">
              <template v-if="row.status==='OPEN'&&(row.kind!=='SWAP'||receive)">
                <el-input v-model.trim="row.scan" placeholder="扫目标码后回车，或手动确认" @keyup.enter="row.scan&&decide(row,'confirm')"/>
                <el-button link type="primary" @click="decide(row,'confirm')">确认实放</el-button>
                <el-button link @click="relocate(row)">改位</el-button>
                <el-button link type="danger" @click="decide(row,'cancel')">取消预留</el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
        <el-dialog v-model="moving" append-to-body title="调整预留位置" width="min(460px,95vw)">
          <p>{{selected?.product}} × {{selected?.qty}} · 原位置 {{selected?.code}}</p>
          <el-select v-model="replacement" filterable placeholder="选择同区目标位置">
            <el-option v-for="b in alternatives" :key="b.id" :value="b.id" :label="b.code+' · 余 '+Number(b.room)"/>
          </el-select>
          <p v-if="!alternatives.length">本区没有可容纳整批的其他位置。</p>
          <el-input style="margin-top:14px" v-model.trim="moveReason" type="textarea" maxlength="500" placeholder="必填改位原因"/>
          <template #footer><el-button @click="moving=false">返回</el-button>
            <el-button type="primary" :loading="busy" :disabled="!replacement||!moveReason" @click="selected&&decide(selected,'move')">保存改位</el-button></template>
        </el-dialog>
      </template>
      <el-table v-else-if="mode==='MOVES'" :data="changes" height="46vh" stripe>
        <el-table-column prop="reservationId" label="预留单" width="80"/>
        <el-table-column prop="product" label="货品"/>
        <el-table-column prop="oldCode" label="原位置"/>
        <el-table-column prop="newCode" label="新位置"/>
        <el-table-column prop="reason" label="改位原因"/>
        <el-table-column prop="operatorId" label="操作人 ID"/>
        <el-table-column prop="createdAt" label="操作时间" min-width="180"/>
      </el-table>
      <el-table v-else-if="mode==='WRONG'" :data="wrongRows" height="50vh" stripe>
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
        <template v-if="mode==='RETIRE'">
          <el-alert :closable="false" type="warning" title="淘汰对所有仓库生效。原位清空后仍保留货号和绑定，TT 库存须另行处理。"/>
          <div style="display:flex;gap:12px;margin:12px 0;align-items:center">
            <el-select v-if="retire" v-model="candidate" filterable clearable placeholder="搜索货品编码或名称" style="width:300px">
              <el-option v-for="g in candidates" :key="g.id" :value="g.id" :label="g.goodsCode+' · '+g.goodsName"/>
            </el-select>
            <el-button v-if="retire" type="warning" :disabled="!candidate||busy" @click="startRetirement">发起淘汰</el-button>
            <el-checkbox v-model="showCancelled">显示已撤销</el-checkbox>
          </div>
          <el-table :data="retireRows" max-height="245" empty-text="暂无淘汰单">
            <el-table-column label="全仓货品" min-width="150"><template #default="{row}">#{{row.id}} · {{row.product}}<br>{{row.name}}</template></el-table-column>
            <el-table-column label="状态" width="150"><template #default="{row}">{{row.status==='MOVING'?'待清仓复核':row.status==='CLEARED'?'已清空，待释放':'已撤销'}}</template></el-table-column>
            <el-table-column prop="original" label="原位余量" width="96"/>
            <el-table-column prop="waiting" label="锁定及待上架" width="120"/>
            <el-table-column prop="retiredQty" label="TT 存量" width="90"/>
            <el-table-column prop="otherQty" label="其他隔离" width="96"/>
            <el-table-column label="操作记录" min-width="155"><template #default="{row}">
              {{row.reason}} · 用户 {{row.startedBy}} · {{row.startedAt}}
              <div v-if="row.reviewedBy">{{row.reviewNote}} · 用户 {{row.reviewedBy}} · {{row.reviewedAt}}</div>
            </template></el-table-column>
            <el-table-column v-if="retire" width="160" label="复核"><template #default="{row}">
              <el-button v-if="row.status!=='CANCELLED'" link type="primary" @click="review?.show(row.id)">释放核查</el-button>
              <template v-if="row.status==='MOVING'">
                <el-button link type="primary" :disabled="!!Number(row.original)||!!Number(row.waiting)" @click="changeRetirement(row,'CLEAR')">原位已清空</el-button>
                <el-button link @click="changeRetirement(row,'CANCEL')">撤销</el-button>
              </template>
            </template></el-table-column>
          </el-table>
          <p>当前仓库可转 TT 的明细 · 每次选择一个来源，按实搬数量确认。已预留的部分请在预留单处理。</p>
        </template>
        <p v-else-if="mode==='SWAP'">仅列出已寄出且等待换货的批次。合格件转 DS，残次件转 CC，请分次确认。按原退供成本回补，不增加采购已收量。错发补货请回原采购单办理。</p>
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
          <el-button v-if="!exit" :disabled="!zone||!target||!qty||!reason||!reference||(mode==='SWAP'&&!tracking)" @click="submit(true)">先预留位置</el-button>
          <el-button :type="exit?'danger':'primary'" :disabled="!zone||(!exit&&!target)||!qty||!reason||!reference||((zone==='SEND'||mode==='SWAP')&&!tracking)" @click="submit(false)">{{exit?'确认出库':'确认已放置'}}</el-button>
        </el-form>
      </template>
    </div>
  </el-dialog>
  <RetirementReview v-if="retire" ref="review"/>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import {api} from '../api'
import RetirementReview from './RetirementReview.vue'
const review=ref<InstanceType<typeof RetirementReview>>()
type Source={kind:string,origin:number,goods:number,product:string,stage:string,code:string,qty:number}
type Bin={id:number,code:string,zone:string,occupied:number|null,lastGoods:number|null,room:number}
type Data={retirements:any[],reservations:Hold[],changes:Record<string,unknown>[],wrong:Record<string,unknown>[],sources:Source[],targets:Bin[],routes:Record<string,string[]>,history:Record<string,unknown>[]}
const props=defineProps<{retire:boolean,goodsList:{id:number,goodsCode:string,goodsName:string}[],warehouseId?:number,manage:boolean,outbound:boolean,receive:boolean}>()
const emit=defineEmits(['changed'])
const names:Record<string,string>={SWAP:'待复验',GOODS:'可用',PENDING:'待上架',RETURN:'已发货',CC:'残次隔离',TG:'待退供应商',PT:'平台待检',TT:'淘汰隔离',DS:'合格待上架',SEND:'寄回供应商',SCRAP:'报废出库'}
const originNames:Record<string,string>={SWAP:'换货',RECEIPT:'采购收货',BIN:'库存',CASE:'批次',ORDER:'出库'}
const root='/api/warehouse-exceptions'
const data=ref<Data>(),open=ref(false),busy=ref(false),mode=ref('CASE'),query=ref(''),src=ref<Source>()
const tracking=ref(''),exchange=ref(false)
const canAct=computed(()=>props.manage&&(mode.value!=='SWAP'||props.receive))
const zone=ref(''),target=ref<number>(),qty=ref(1),reason=ref(''),reference=ref(''),scan=ref('')
const matches=(row:object)=>Object.values(row).join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
type Hold={id:number,kind:string,zone:string,revision:number,goods:number,product:string,qty:number,code:string,status:string,scan?:string}
const showClosed=ref(false),moving=ref(false),selected=ref<Hold>(),replacement=ref<number>(),moveReason=ref('')
const holds=computed(()=>data.value?.reservations.filter(r=>(showClosed.value||r.status==='OPEN')&&matches(r))||[])
const changes=computed(()=>data.value?.changes.filter(matches)||[])
const count=computed(()=>data.value?.reservations.filter(r=>r.status==='OPEN').length||0)
const alternatives=computed(()=>data.value?.targets.filter(b=>b.zone===selected.value?.zone&&Number(b.room)>=Number(selected.value?.qty)&&
  (b.zone==='DS'||b.occupied==null||(b.occupied===selected.value?.goods&&b.lastGoods===selected.value?.goods)))||[])
function relocate(row:Hold){
  selected.value=row;replacement.value=undefined;moveReason.value='';moving.value=true
}
async function decide(row:Hold,operation:'confirm'|'cancel'|'move'){
  if(busy.value)return
  const body=JSON.stringify({warehouseId:props.warehouseId,revision:row.revision,target:replacement.value,reason:moveReason.value,scan:row.scan})
  if(operation==='cancel'||(operation==='confirm'&&!row.scan)){
    try{await ElMessageBox.confirm(row.product+' × '+Number(row.qty)+' → '+row.code,operation==='cancel'?'确认未放置并取消预留？':'确认已按数量放好并记账？')}catch{return}
  }
  busy.value=true
  try{
    await api(root+'/reservations/'+row.id+'/'+operation,{method:'POST',body})
    moving.value=false
    ElMessage.success(operation==='move'?'已改位，请核对新位置':operation==='confirm'?'实放已记账':'预留已释放')
    emit('changed');await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
const candidate=ref<number>(),showCancelled=ref(false)
const ongoing=computed(()=>new Map((data.value?.retirements||[]).filter(r=>r.status!=='CANCELLED').map(r=>[r.goods,r])))
const candidates=computed(()=>props.goodsList.filter(g=>!ongoing.value.has(g.id)))
const retireRows=computed(()=>data.value?.retirements.filter(r=>(showCancelled.value||r.status!=='CANCELLED')&&matches(r))||[])
const sources=computed(()=>data.value?.sources.filter(s=>matches(s)&&(mode.value==='RETIRE'
  ? s.kind==='BIN'&&ongoing.value.has(s.goods) : s.kind===mode.value))||[])
function startRetirement(){
  const g=candidates.value.find(x=>x.id===candidate.value)
  if(g)void changeRetirement({goods:g.id,product:g.goodsCode,id:0},'START')
}
async function changeRetirement(row:any,action:string){
  if(busy.value)return
  const message=action==='START'?'全仓暂停新采购、正式上架、补货和正常拣货。先结清分箱和拣货任务。':
    action==='CLEAR'?'请确认已现场核对所有日常位、备货箱及待上架位。此步骤不会释放编号，复核后不能撤销。':
    '恢复正常业务。已转入 TT 的库存仍留在隔离区。'
  let note=''
  try{
    note=(await ElMessageBox.prompt(message,row.product+' · 填写原因或复核说明',{inputPattern:/^.{1,500}$/,inputErrorMessage:'请输入 1 至 500 字'})).value.trim()
  }catch{return}
  if(!note)return ElMessage.warning('请填写说明')
  busy.value=true
  try{
    await api(root+'/retire',{method:'POST',body:JSON.stringify({goods:row.goods,revision:row.id,action,note})})
    candidate.value=undefined
    ElMessage.success('淘汰单已更新')
    emit('changed')
    await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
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
const options=computed(()=>mode.value==='RETIRE'?['TT']:(data.value?.routes[src.value?.stage||'']||[]).filter(z=>!isExit(z)||props.outbound))
const bins=computed(()=>(data.value?.targets||[]).filter(b=>b.zone===zone.value&&Number(b.room)>=qty.value&&
  (zone.value==='DS'||b.occupied==null||(b.occupied===src.value?.goods&&b.lastGoods===src.value?.goods)))
  .sort((a,b)=>Number(b.occupied!=null)-Number(a.occupied!=null)))
watch(bins,()=>{target.value=bins.value[0]?.id;scan.value=''})
watch(target,()=>scan.value='')
watch(query,()=>src.value=undefined)
watch(()=>props.warehouseId,()=>{moving.value=false;open.value=false;data.value=undefined})
let key=''
function reset(){src.value=undefined;query.value=''}
function choose(s:Source){
  if(!canAct.value)return
  src.value=s;zone.value=options.value[0]||'';qty.value=Math.min(1,Number(s.qty))
  reference.value='';reason.value='';scan.value='';tracking.value='';exchange.value=false
  if(mode.value==='RETIRE'){
    const row=ongoing.value.get(s.goods)
    reference.value='TT-'+row.id
    reason.value=row.reason
    qty.value=Number(s.qty)
  }
  key=Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-')
}
async function load(){
  reset();busy.value=true;data.value=undefined
  try{data.value=await api<Data>(root+'?warehouseId='+props.warehouseId)}
  catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function submit(planning:boolean){
  if(!src.value||busy.value)return
  const body=JSON.stringify({warehouseId:props.warehouseId,kind:src.value.kind,origin:src.value.origin,destination:zone.value,
    tracking:tracking.value,exchange:zone.value==='SEND'&&exchange.value,target:exit.value?null:target.value,quantity:qty.value,ref:reference.value,reason:reason.value,scan:planning?null:scan.value,requestKey:key})
  const label=zone.value==='SEND'?(exchange.value?'退回换货':'仅退货')+' · '+tracking.value+' · 扣减库存和成本':exit.value?'将扣减库存和成本':bins.value.find(b=>b.id===target.value)?.code
  try{await ElMessageBox.confirm(src.value.product+' × '+qty.value+' → '+names[zone.value]+' · '+label+(planning?'，预留整箱，暂不记账？':'，确认实物已处理？'),'核对处理单')}catch{return}
  busy.value=true
  try{
    const result=await api<{id:number}>(planning?root+'/reserve':root,{method:'POST',body})
    ElMessage.success((planning?'已生成预留单 #':'已记账，处理单 #')+result.id)
    emit('changed');mode.value=planning?'HOLD':mode.value==='RETIRE'?'RETIRE':mode.value==='SWAP'||(zone.value==='SEND'&&exchange.value)?'SWAP':'CASE';await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
<style scoped>
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:0 16px}
</style>
