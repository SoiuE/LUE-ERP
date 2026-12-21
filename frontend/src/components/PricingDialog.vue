<template>
  <el-dialog v-model="visible" append-to-body :title="'定价与核价 · '+subject.label" width="min(960px,96vw)" :close-on-click-modal="false" :before-close="close">
    <div v-loading="busy">
      <p>{{xp?'使用已保存的选品规格，未保存修改不参与试算。请手填每件预计包装费。':'使用成本试算中所选仓库的单件成本。已含在仓库均价中的费用不要再次添加。'}} 金额均为人民币。</p>
      <el-form label-position="top" :disabled="busy">
        <div class="grid">
          <el-form-item v-if="xp" label="销售规格">
            <el-select v-model="form.suffix" @change="resetPrices">
              <el-option v-for="s in data.specs" :key="s.suffix" :value="s.suffix" :label="s.suffix"/>
            </el-select>
          </el-form-item>
          <el-form-item label="目标店铺（可选）">
            <el-select v-model="form.shopId" clearable placeholder="通用" @change="resetPrices">
              <el-option v-for="s in data.shops" :key="s.id" :value="s.id" :label="s.name"/>
            </el-select>
          </el-form-item>
          <el-form-item label="单件货品成本">{{base??'请先保存采购价及规格'}}</el-form-item>
          <el-form-item label="单件包装费"><el-input-number v-model="form.packaging" :controls="false" :min="0" :precision="4" :disabled="!xp||busy"/></el-form-item>
        </div>
        <div class="bar">
          <el-select style="max-width:320px" v-model="form.ruleId" @change="applyRule" placeholder="选择定价模板">
            <el-option v-for="r in data.rules" :key="r.id" :value="r.id" :label="r.name+' · V'+r.versionNo+(r.discount==null?'（旧版）':'')"/>
          </el-select>
          <template v-if="manage">
            <el-button @click="editRule(false)">新建模板</el-button>
            <el-button v-if="rule" @click="editRule(true)">新增版本</el-button>
          </template>
        </div>
        <el-alert v-if="rule && rule.discount==null" type="warning" :closable="false" title="旧版按利润率定价，请新增版本并填写每件利润与活动折扣。历史记录保留。"/>
        <p v-else-if="!data.rules?.length">{{manage?'请先新建定价模板。':'请联系管理员创建定价模板。'}}</p>
        <div v-if="rule?.discount!=null" class="grid">
          <el-form-item label="每件目标利润（元）"><el-input-number v-model="form.targetProfit" :min="0" :precision="4" :controls="false"/></el-form-item>
          <el-form-item label="平台活动折扣（%）"><el-input-number v-model="form.discount" :min="0" :max="100" :precision="4" :controls="false"/></el-form-item>
          <el-form-item label="单件其他固定费用">¥{{rule.fixedCost}} · {{roundings[rule.rounding]}}</el-form-item>
        </div>
        <div class="formula">
          <b>建议标价 =（单件总成本 + 目标利润）÷（活动折扣 ÷ 100）</b>
          <template v-if="live">
            <div>成本 = 货品 {{base}} + 包装 {{form.packaging}} + 其他 {{rule.fixedCost}} = {{live.cost}} 元</div>
            <strong>（{{live.cost}} + {{form.targetProfit}}）÷ {{live.factor}} ≈ {{live.raw}} 元 → 标价 ¥{{live.price}}</strong>
          </template>
          <div>七折填 70，不打折填 100。修改利润和折扣仅影响本次记录。</div>
        </div>
        <p>申报价和核价按折前标价填写。试算优先使用核价，其次申报价，未填写时用建议标价。</p>
        <div class="grid">
          <el-form-item label="平台申报价（可选）"><el-input-number v-model="form.declared" :min="0.01" :precision="2" :controls="false"/></el-form-item>
          <el-form-item label="平台核价（可选）"><el-input-number v-model="form.approved" :min="0.01" :precision="2" :controls="false"/></el-form-item>
          <el-form-item label="调价备注"><el-input v-model="form.note" maxlength="500"/></el-form-item>
        </div>
        <div v-if="result" class="summary">
          <span>建议价 <b>¥{{result.suggested}}</b></span>
          <span>{{form.approved?'核价':form.declared?'申报价':'建议价'}}试算 <b>¥{{result.price}}</b></span>
          <span>预计利润 <b>¥{{result.profit}}</b></span>
          <span>预计利润率 <b>{{result.marginPct}}%</b></span>
        </div>
        <p v-if="result">折后价 = {{result.price}} × {{live?.factor}} = {{result.activityPrice}} 元。预计利润 = {{result.activityPrice}} − {{result.cost}} ≈ {{result.profit}} 元。利润率按折后价计算。</p>
        <el-alert v-if="result && result.below" type="warning" :closable="false" :title="result.profit<0?'按当前价格预计亏损':'低于目标利润金额'"/>
        <div class="bar">
          <el-button type="primary" :disabled="!live" @click="calculate(false)">试算</el-button>
          <el-button :disabled="!result" @click="calculate(true)">保存本次核价记录</el-button>
          <small>仅记录，不修改商品价格、实际利润或平台数据。</small>
        </div>
      </el-form>
      <h4>最近 100 条记录 · {{xp?'本选品全部规格':'本 SKU 全部仓库'}}</h4>
      <el-table :data="data.history" max-height="250" empty-text="暂无保存记录">
        <el-table-column type="expand"><template #default="{row}">
          <template v-if="row.discount!=null">
            <p>{{row.operator}} · 货品 {{row.goodsCost}} + 包装 {{row.packaging}} + 其他 {{row.fixedCost}} · {{roundings[row.rounding]}}</p>
            <p>建议标价 =（{{total(row.goodsCost,row.packaging,row.fixedCost)}} + {{row.targetProfit}}）÷ {{factor(row.discount)}} → ¥{{row.suggested}} · 试算折后价 ¥{{row.activityPrice}}</p>
          </template>
          <p v-else>旧版利润率模板 · {{row.operator}} · 货品 ¥{{row.goodsCost}} · 包装 ¥{{row.packaging}} · 固定费用 ¥{{row.fixedCost}} · 费率 {{row.fee}}% · 目标 {{row.margin}}% · {{roundings[row.rounding]}}</p>
          <p>{{row.note||'无备注'}}</p>
        </template></el-table-column>
        <el-table-column label="记录时间" width="162"><template #default="{row}">{{formatChinaDateTime(row.createdAt)}}</template></el-table-column>
        <el-table-column label="店铺 / 规格或仓库" min-width="150"><template #default="{row}">{{row.shopName||(row.scoped?'指定店铺':'通用')}} · {{row.suffix||row.warehouseName}}</template></el-table-column>
        <el-table-column label="模板" min-width="125"><template #default="{row}">{{row.name}} V{{row.versionNo}}</template></el-table-column>
        <el-table-column prop="suggested" label="建议价"/>
        <el-table-column prop="declared" label="申报价"/>
        <el-table-column prop="approved" label="核价"/>
        <el-table-column prop="profit" label="预计利润" width="100"/>
        <el-table-column label="利润率" width="110"><template #default="{row}">{{row.marginPct}}%</template></el-table-column>
      </el-table>
    </div>
  </el-dialog>
  <el-dialog v-model="editing" append-to-body width="min(540px,96vw)" title="定价模板" :before-close="close" :close-on-click-modal="false">
    <el-form label-position="top" :disabled="busy">
      <el-form-item label="模板名称"><el-input v-model.trim="draft.name" maxlength="60" :disabled="!!draft.previous||busy"/></el-form-item>
      <div class="grid">
        <el-form-item label="每件目标利润（元）"><el-input-number v-model="draft.targetProfit" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="平台活动折扣（%）"><el-input-number v-model="draft.discount" :max="100" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="单件其他固定费用（元）"><el-input-number v-model="draft.fixed" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="舍入方式"><el-select v-model="draft.rounding"><el-option v-for="(label,key) in roundings" :key="key" :label="label" :value="key"/></el-select></el-form-item>
      </div>
      <p>建议标价 =（单件总成本 + 目标利润）÷ 折扣系数。七折填 70，折扣系数为 0.7。保存立即生效，已保存的旧核价记录保留原版本。</p>
      <div class="formula" v-if="preview">按当前成本预览<strong>（{{preview.cost}} + {{draft.targetProfit}}）÷ {{preview.factor}} ≈ {{preview.raw}} 元 → 标价 ¥{{preview.price}}</strong></div>
      <el-button type="primary" :loading="busy" @click="saveRule">保存模板</el-button>
    </el-form>
  </el-dialog>
</template>
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
import {formatChinaDateTime} from '../utils/chinaTime'
defineProps<{manage?:boolean}>()
const subject=ref<any>({}),data=ref<any>({}),form=ref<any>({}),draft=ref<any>({}),result=ref<any>()
const visible=ref(false),editing=ref(false),busy=ref(false)
const roundings:Record<string,string>={CENT:'向上到分',TENTH:'向上到角',NEAREST:'四舍五入到分'}
const xp=computed(()=>subject.value.type==='XP')
const path=computed(()=>'/api/pricing/'+subject.value.type+'/'+subject.value.id)
const rule=computed(()=>data.value.rules?.find((r:any)=>r.id===form.value.ruleId))
const base=computed(()=>xp.value?data.value.specs?.find((s:any)=>s.suffix===form.value.suffix)?.cost:subject.value.goodsCost)
watch(form,()=>result.value=null,{deep:true,flush:'sync'})
function applyRule(){
  form.value.targetProfit=rule.value?.targetProfit
  form.value.discount=rule.value?.discount
}
const scaled=(x:number)=>BigInt(Number(x).toFixed(4).replace('.',''))
function total(a:number,b:number,c:number){return Number(scaled(a)+scaled(b)+scaled(c))/10000}
function factor(pct:number){return Number((Number(pct)/100).toFixed(6))}
function formula(goods:number,pack:number,fixed:number,target:number,discount:number,rounding:string){
  if([goods,pack,fixed,target,discount].some(x=>x==null||!Number.isFinite(Number(x))||x<0||x>=1e20)||!goods||discount<=0||discount>100)return null
  const cost=scaled(goods)+scaled(pack)+scaled(fixed)
  const divisor=scaled(discount)
  if(!divisor)return null
  const scale=rounding==='TENTH'?10n:100n
  const numerator=(cost+scaled(target))*100n
  const rounded=(numerator*scale+(rounding==='NEAREST'?divisor/2n:divisor-1n))/divisor
  return {cost:Number(cost)/10000,factor:factor(discount),raw:(Number(numerator)/Number(divisor)).toFixed(6),price:(Number(rounded)/Number(scale)).toFixed(2)}
}
const live=computed(()=>rule.value?.discount==null?null:formula(base.value,form.value.packaging,rule.value.fixedCost,form.value.targetProfit,form.value.discount,rule.value.rounding))
const preview=computed(()=>formula(base.value,form.value.packaging,draft.value.fixed,draft.value.targetProfit,draft.value.discount,draft.value.rounding))
function resetPrices(){form.value.declared=null;form.value.approved=null;form.value.note=''}
function close(done:()=>void){if(!busy.value)done()}
async function run(fn:()=>Promise<void>){
  if(busy.value)return
  busy.value=true
  try{await fn()}catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function load(){data.value=await api<any>(path.value)}
function open(target:any){
  return run(async()=>{
    subject.value=target
    await load()
    form.value={warehouseId:target.warehouseId,packaging:target.packageCost,suffix:data.value.specs[0]?.suffix}
    visible.value=true
  })
}
function editRule(update:boolean){
  const r=rule.value
  draft.value=update?{name:r.name,targetProfit:r.targetProfit,discount:r.discount,fixed:r.fixedCost,rounding:r.rounding,previous:r.id}:{fixed:0,rounding:'CENT',discount:70}
  editing.value=true
}
function saveRule(){
  return run(async()=>{
    const id=await api<number>('/api/pricing/rules',{method:'POST',body:JSON.stringify(draft.value)})
    editing.value=false
    await load()
    form.value.ruleId=id
    applyRule()
  })
}
function calculate(save:boolean){
  return run(async()=>{
    result.value=await api<any>(path.value,{method:'POST',body:JSON.stringify({...form.value,expectedGoods:base.value,save})})
    if(save){result.value=null;ElMessage.success('已保存定价记录');await load()}
  })
}
defineExpose({open})
</script>
<style scoped>
.formula{background:#eff6ff;padding:15px 18px;line-height:1.85;border-radius:10px;color:#294969;margin:12px 0}
.formula strong{display:block;color:#116953;font-size:18px;overflow-wrap:anywhere}
.grid,.summary{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:0 14px}
.bar{display:flex;flex-wrap:wrap;align-items:center;gap:10px;margin:14px 0}
.summary{padding:18px;background:#eff6ff;border-radius:10px;gap:16px;color:#224260}
.summary b{display:block;font-size:20px;margin-top:6px}
p,small{color:#546579;line-height:1.6;overflow-wrap:anywhere}
</style>
