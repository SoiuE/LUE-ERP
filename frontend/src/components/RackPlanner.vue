<template>
  <el-button :disabled="!warehouseId" type="primary" @click="open=true">批量排位</el-button>
  <el-dialog v-model="open" title="批量排位与标签" width="min(1000px,96vw)" append-to-body>
    <el-form label-position="top" :disabled="busy" class="rack-fields">
      <el-form-item label="存放区域"><el-select v-model="form.area"><el-option v-for="(name,k) in zones" :key="k" :label="name" :value="k"/></el-select></el-form-item>
      <el-form-item label="货架编码"><el-input v-model.trim="form.shelf" maxlength="32"/></el-form-item>
      <el-form-item :label="form.area==='RC'?'货品品类代码':'箱号前缀'"><el-input v-model.trim="form.category" maxlength="16"/></el-form-item>
      <el-form-item label="起始号"><el-input-number v-model="form.start" :min="1" :precision="0" controls-position="right"/></el-form-item>
      <el-form-item label="结束号"><el-input-number v-model="form.end" :min="1" :precision="0" controls-position="right"/></el-form-item>
      <el-form-item label="新库位容量（选填）"><el-input-number v-model="form.capacity" :min="0.0001" :precision="4" :controls="false" placeholder="留空不限制"/></el-form-item>
      <el-form-item label="层数"><el-input-number v-model="count" :min="1" :max="100" :precision="0" controls-position="right" @change="resize"/></el-form-item>
      <el-form-item label="统一格数"><el-input-number v-model="uniform" :min="1" :max="500" :precision="0" controls-position="right"/></el-form-item>
      <el-form-item label="批量设置"><el-button @click="form.widths.fill(uniform)">应用到每层</el-button></el-form-item>
      <el-form-item label="按层分配"><el-switch v-model="form.topDown" inline-prompt active-text="从上往下" inactive-text="从下往上"/></el-form-item>
      <el-form-item label="面对货架"><el-switch v-model="form.rightFirst" inline-prompt active-text="从右往左" inactive-text="从左往右"/></el-form-item>
    </el-form>
    <div class="rack-widths">
      <label v-for="(_,i) in form.widths" :key="i">第 {{i+1}} 层
        <el-input-number v-model="form.widths[i]" size="small" :min="1" :max="500" :precision="0" controls-position="right"/>
      </label>
    </div>
    <p>第 1 层为底层，共 {{capacity}} 格。仅对新建空位设置容量，跳过已建和冲突格，后续编号不前移。每次最多 1000 格。</p>
    <template v-if="result">
      <el-alert v-if="result.remaining" type="warning" :closable="false">
        还有 {{result.remaining}} 个编号未安排，下一架从 {{result.next}} 开始。
        <el-button link @click="continueRack">改用下一架</el-button>
      </el-alert>
      <div class="rack-labels">
        <el-tag v-for="g in groups" :key="g.level" :type="g.blocked?'warning':'success'">第 {{g.level}} 层 · {{g.label}}{{g.blocked?'（有冲突）':''}}</el-tag>
      </div>
      <el-table :data="result.cells" max-height="275" size="small" @selection-change="pick">
        <el-table-column type="selection" :selectable="printable" width="44"/>
        <el-table-column label="箱签 / 库位编码" prop="code" min-width="150"/>
        <el-table-column label="实际位置" prop="address" min-width="170"/>
        <el-table-column label="层" prop="level" width="64"/>
        <el-table-column label="格" prop="slot" width="64"/>
        <el-table-column label="状态" width="105"><template #default="{row}"><el-tag :type="printable(row)?'success':'warning'">{{row.state}}</el-tag></template></el-table-column>
      </el-table>
    </template>
    <template #footer>
      <span v-if="result">可新增 {{available}} · 冲突或停用 {{blocked}}　</span>
      <el-checkbox v-model="full">完整层牌</el-checkbox>　
      <el-button :disabled="!groups.some(g=>!g.blocked)" @click="print(true)">打印无冲突层牌</el-button>
      <el-button :disabled="!selected.length" @click="print(false)">打印选中箱签</el-button>
      <el-button :loading="busy" @click="run(false)">预览排位</el-button>
      <el-button type="primary" :loading="busy" :disabled="!available" @click="run(true)">保存 {{available}} 个空位</el-button>
    </template>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,reactive,ref,watch} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
type Cell={code:string;address:string;level:number;slot:number;state:string}
type Result={cells:Cell[];added:number;next:number;remaining:number}
const props=defineProps<{warehouseId?:number}>()
const emit=defineEmits<{changed:[]}>()
import {zones as allZones} from '../utils/zones'
const zones=Object.fromEntries(Object.entries(allZones).filter(([key])=>key!=='BH'))
const form=reactive({area:'RC',shelf:'TZ-A',category:'TZ',start:1,end:50,widths:[10,10,10,10,10],topDown:false,rightFirst:false,capacity:undefined as number|undefined})
const count=ref(5),uniform=ref(10),busy=ref(false),open=ref(false),full=ref(false)
const result=ref<Result>(),selected=ref<Cell[]>([])
const payload=computed(()=>JSON.stringify({...form,warehouseId:props.warehouseId}))
watch(payload,()=>{result.value=undefined;selected.value=[]},{flush:'sync'})
const capacity=computed(()=>form.widths.reduce((a,b)=>a+b,0))
const printable=(cell:Cell)=>['可新增','已建'].includes(cell.state)
const available=computed(()=>result.value?.cells.filter(c=>c.state==='可新增').length||0)
const blocked=computed(()=>result.value?.cells.filter(c=>!printable(c)).length||0)
function resize(){form.widths=Array.from({length:count.value},(_,i)=>form.widths[i]??uniform.value)}
function continueRack(){if(result.value){form.start=result.value.next;form.shelf=''}}
function pick(rows:Cell[]){selected.value=rows}
const groups=computed(()=>{
  const levels=new Map<number,Cell[]>()
  for(const cell of result.value?.cells??[]){
    if(!levels.has(cell.level))levels.set(cell.level,[])
    levels.get(cell.level)!.push(cell)
  }
  return Array.from(levels,([level,rows])=>{
    const start=rows[0].code,end=rows[rows.length-1].code
    const short=(code:string)=>String(Number(code.split('-').pop())).padStart(2,'0')
    const label=full.value?start+' 至 '+end:start.slice(0,start.lastIndexOf('-')+1)+short(start)+' 至 '+short(end)
    return {level,label,blocked:rows.some(c=>!printable(c))}
  })
})
async function run(save:boolean){
  if(busy.value)return
  const body=payload.value
  busy.value=true
  try{
    const data=await api<Result>('/api/warehouse-locations/rack-plan?save='+save,{method:'POST',body})
    if(body===payload.value){result.value=data;selected.value=[]}
    if(save){ElMessage.success('已新增 '+data.added+' 个空位');emit('changed')}
  }catch(e){result.value=undefined;ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function print(levels:boolean){
  const win=window.open('','_blank')
  if(!win)return ElMessage.warning('请允许打开打印窗口')
  win.document.title=levels?'货架层牌':'库位箱签'
  const labels=levels?groups.value.filter(g=>!g.blocked).map(g=>[g.label,form.shelf+' · 第 '+g.level+' 层']):selected.value.map(c=>[c.code,c.address])
  for(const [title,sub] of labels){
    const box=win.document.createElement('section')
    box.style.cssText='display:inline-block;text-align:center;border:1px dashed #666;padding:6mm;min-width:65mm;break-inside:avoid;font:16px sans-serif'
    const heading=win.document.createElement('strong')
    heading.style.cssText='display:block;font-size:28px;margin-bottom:4mm'
    heading.textContent=title
    box.append(heading,sub)
    win.document.body.append(box)
  }
  win.focus()
  win.print()
}
</script>
<style scoped>
.rack-fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(152px,1fr));gap:0 15px}
.rack-fields .el-input-number{width:100%}
.rack-widths,.rack-labels{display:flex;flex-wrap:wrap;gap:12px;margin:10px 0;max-height:150px;overflow:auto}
.rack-widths .el-input-number{width:95px;margin-left:6px}
</style>
