<template>
  <el-button :disabled="!warehouseId" @click="open=true">BH 备货箱</el-button>
  <el-dialog v-model="open" title="BH 备货箱" width="min(1120px,96vw)" top="5vh" @open="load">
    <el-tabs v-model="tab">
      <el-tab-pane label="箱位与标签" name="list">
        <p>按货品号找层，再看商品插卡。首次开箱请在待上架分箱时核对固定地址。仅列出分段建架的箱位。</p>
        <div class="tools">
          <el-select v-model="shelf" clearable placeholder="全部货架" style="width:155px" @change="tier=undefined">
            <el-option v-for="s in shelves" :key="s" :value="s"/>
          </el-select>
          <el-select v-model="tier" clearable placeholder="全部层" style="width:120px">
            <el-option v-for="n in tiers" :key="n" :value="n" :label="'第 '+n+' 层'"/>
          </el-select>
          <el-input v-model="search" clearable placeholder="地址、箱码或货品号" style="width:200px"/>
          <el-button @click="load">刷新</el-button>
        </div>
        <el-table :data="filtered" height="42vh" row-key="address" @selection-change="select">
          <el-table-column type="selection" width="45"/>
          <el-table-column label="固定地址" prop="address" min-width="155"/>
          <el-table-column label="本层货号" min-width="155"><template #default="{row}">{{range(row)}}<div v-if="row.reason">溢出 · {{row.reason}}</div></template></el-table-column>
          <el-table-column label="容量" prop="capacity" width="92"/>
          <el-table-column label="商品插卡" min-width="135"><template #default="{row}"><b>{{row.product || '—'}}</b> {{row.seq ? '箱 '+pad(row.seq) : ''}}</template></el-table-column>
          <el-table-column label="生效箱码" min-width="165"><template #default="{row}">{{row.state==='ACTIVE'?row.label:'—'}}</template></el-table-column>
          <el-table-column label="状态" width="95"><template #default="{row}">{{row.status!=='ACTIVE'?'已停用':row.state==='ACTIVE'?'已开箱':row.state?'预留':'空闲'}}</template></el-table-column>
          <el-table-column v-if="manage" width="105"><template #default="{row}">
            <el-popconfirm v-if="row.state==='ACTIVE'" title="确认已清空实物并撤下旧插卡？释放后原箱码失效。" width="270" @confirm="release(row)">
              <template #reference><el-button link type="danger">释放空箱</el-button></template>
            </el-popconfirm>
          </template></el-table-column>
        </el-table>
        <div class="tools">
          <span>打印{{selected.length?'勾选的 '+selected.length+' 格':'当前筛选结果'}}</span>
          <el-button :disabled="!printRows.length" @click="print('level')">层牌</el-button>
          <el-button :disabled="!printRows.length" @click="print('address')">固定位置牌</el-button>
          <el-button type="primary" :disabled="!cards.length" @click="print('card')">商品插卡（{{cards.length}}）</el-button>
        </div>
      </el-tab-pane>
      <el-tab-pane v-if="manage" label="分段建架" name="plan">
        <el-form label-position="top" :disabled="busy">
          <div class="fields">
            <el-form-item label="品类"><el-input v-model.trim="category" maxlength="16"/></el-form-item>
            <el-form-item label="货架（自动加 BH-）"><el-input v-model.trim="rack" maxlength="32"/></el-form-item>
            <el-form-item label="单箱容量"><el-input-number v-model="capacity" :min="1"/></el-form-item>
          </div>
          <div class="fields">
            <el-form-item label="起始货号"><el-input-number v-model="first" :min="1"/></el-form-item>
            <el-form-item label="层数"><el-input-number v-model="count" :min="1" :max="100"/></el-form-item>
            <el-form-item label="每层覆盖货号数"><el-input-number v-model="span" :min="1"/></el-form-item>
            <el-form-item label="每层实体格数"><el-input-number v-model="slots" :min="1" :max="500"/></el-form-item>
            <el-button @click="fill">统一填入下表</el-button>
          </div>
          <p>以下表格为最终配置，可逐层调整。号段与实体格数独立，预览和建架均不增加库存。</p>
          <el-table :data="levels" max-height="32vh">
            <el-table-column type="index" label="层"/>
            <el-table-column v-for="k in keys" :key="k" :label="titles[k]" min-width="165">
              <template #default="{row}"><el-input-number v-model="row[k]" :precision="0" :min="1"/></template>
            </el-table-column>
          </el-table>
        </el-form>
        <div class="tools">
          <el-button :loading="busy" @click="run(false)">检查并预览</el-button>
          <el-button type="primary" :disabled="!preview.length" :loading="busy" @click="run(true)">创建 {{preview.length}} 格</el-button>
        </div>
        <div class="addresses">{{preview.join('　')}}</div>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage} from 'element-plus'
import JsBarcode from 'jsbarcode'
import {api} from '../api'
type Box={reason?:string,address:string,shelf:string,tier:number,category:string,lowNo:number,highNo:number,cardId:number,product:string,seq:number,label:string,state:string,status:string}
const props=defineProps<{warehouseId?:number,manage:boolean}>()
const emit=defineEmits(['changed'])
const root='/api/warehouse-locations/'
const open=ref(false),busy=ref(false),tab=ref('list'),search=ref(''),shelf=ref(''),tier=ref<number>()
const boxes=ref<Box[]>([]),selected=ref<Box[]>([])
const shelves=computed(()=>[...new Set(boxes.value.map(b=>b.shelf))])
const tiers=computed(()=>[...new Set(boxes.value.filter(b=>!shelf.value||b.shelf===shelf.value).map(b=>b.tier))])
const filtered=computed(()=>boxes.value.filter(b=>(!shelf.value||b.shelf===shelf.value)&&(!tier.value||b.tier===tier.value)
  &&[b.address,b.product,b.label].join(' ').includes(search.value.trim().toUpperCase())))
const select=(rows:Box[])=>{selected.value=rows}
const printRows=computed(()=>selected.value.length?selected.value:filtered.value)
const cards=computed(()=>printRows.value.filter(b=>b.state==='ACTIVE'&&b.status==='ACTIVE'))
const pad=(n:number,width=2)=>String(n).padStart(width,'0')
const range=(b:Box)=>b.category+'-'+pad(b.lowNo,4)+' ～ '+pad(b.highNo,4)
const category=ref('TZ'),rack=ref('TZ-A'),capacity=ref(50),first=ref(1),count=ref(4),span=ref(25),slots=ref(6)
const keys=['first','last','slots'] as const,titles={first:'起号',last:'止号',slots:'实体格数'}
const levels=ref<{first:number,last:number,slots:number}[]>([]),preview=ref<string[]>([])
function fill(){
  levels.value=Array.from({length:count.value},(_,i)=>({first:first.value+i*span.value,last:first.value+(i+1)*span.value-1,slots:slots.value}))
}
fill()
const payload=computed(()=>JSON.stringify({warehouseId:props.warehouseId,category:category.value,shelf:rack.value,capacity:capacity.value,levels:levels.value}))
watch([payload,first,count,span,slots],()=>preview.value=[])
watch(()=>props.warehouseId,()=>{open.value=false;boxes.value=[];shelf.value='';tier.value=undefined})
async function load(){
  const id=props.warehouseId
  selected.value=[]
  boxes.value=[]
  try{
    const data=await api<{items:Box[]}>(root+'bh-boxes?warehouseId='+id)
    if(id===props.warehouseId)boxes.value=data.items
  }catch(e){ElMessage.error((e as Error).message)}
}
async function run(save:boolean){
  if(busy.value)return
  busy.value=true
  try{
    const body=payload.value
    const result=await api<{addresses:string[]}>(root+'bh-plan?save='+save,{method:'POST',body})
    if(body!==payload.value)return
    if(!save){preview.value=result.addresses;return}
    preview.value=[]
    shelf.value=rack.value.toUpperCase();tier.value=undefined;search.value='';tab.value='list'
    ElMessage.success('已创建 '+result.addresses.length+' 个空格')
    emit('changed');await load()
  }catch(e){preview.value=[];ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function release(b:Box){
  try{
    await api(root+'bh-cards/'+b.cardId+'/release',{method:'POST'})
    ElMessage.success('已恢复固定地址 '+b.address+(b.reason?'，请更新相关层牌':''))
    emit('changed');await load()
  }catch(e){ElMessage.error((e as Error).message)}
}
function directions(b:Box){
  return boxes.value.filter(x=>x.reason&&x.state==='ACTIVE'&&x.category===b.category).flatMap(x=>{
    const no=Number(x.product.split('-').pop())
    if(x.shelf===b.shelf&&x.tier===b.tier)return ['另存 '+x.product+' · '+x.address]
    if(no>=b.lowNo&&no<=b.highNo)return [x.product+' 另见 '+x.address]
    return []
  })
}
function print(kind:'level'|'address'|'card'){
  const win=window.open('','_blank')
  if(!win)return ElMessage.warning('请允许打开打印窗口')
  const seen=new Set<string>()
  for(const b of kind==='card'?cards.value:printRows.value){
    const level='BH-'+b.shelf+' · 第 '+b.tier+' 层'
    if(kind==='level'&&seen.has(level))continue
    seen.add(level)
    const doc=win.document,box=doc.createElement('section'),title=doc.createElement('strong')
    box.style.cssText='display:inline-block;text-align:center;padding:5mm;border:1px dashed #777;break-inside:avoid;font:18px sans-serif'
    title.style.cssText='display:block;font-size:36px'
    title.textContent=kind==='level'?range(b):kind==='address'?b.address:b.product
    box.append(title,kind==='card'?'备货箱 '+pad(b.seq)+' · '+b.address:level)
    if(kind==='level'){
      for(const text of directions(b)){
        const line=doc.createElement('div')
        line.textContent=text
        box.append(line)
      }
    }
    if(kind!=='level'){
      const svg=document.createElementNS('http://www.w3.org/2000/svg','svg')
      JsBarcode(svg,kind==='card'?b.label:b.address,{format:'CODE128',height:58,width:2})
      svg.style.cssText='display:block;max-width:95mm;height:auto;margin:auto'
      box.append(svg)
    }
    doc.body.append(box)
  }
  win.focus();win.print()
}
</script>
<style scoped>
.tools,.fields{display:flex;align-items:center;flex-wrap:wrap;gap:10px;margin:12px 0}
.fields .el-form-item{width:165px;margin:0}
.addresses{max-height:14vh;overflow:auto;line-height:2}
</style>
