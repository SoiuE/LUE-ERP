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
          <el-select style="max-width:320px" v-model="form.ruleId" placeholder="选择定价模板">
            <el-option v-for="r in data.rules" :key="r.id" :value="r.id" :label="r.name+' · V'+r.versionNo"/>
          </el-select>
          <template v-if="manage">
            <el-button @click="editRule(false)">新建模板</el-button>
            <el-button v-if="rule" @click="editRule(true)">新增版本</el-button>
          </template>
        </div>
        <p v-if="rule">目标利润率 {{rule.margin}}% · 平台费率 {{rule.fee}}% · 每件其他固定费用 ¥{{rule.fixedCost}} · {{roundings[rule.rounding]}}</p>
        <p v-else-if="!data.rules?.length">{{manage?'请先新建模板，明确填写目标利润率和平台费率。':'请联系有模板管理权限的账号创建规则。'}}</p>
        <p>建议价 =（货品 + 包装 + 固定费用）÷（1 − 平台费率 − 目标利润率）</p>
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
        <el-alert v-if="result && result.marginPct<rule.margin" type="warning" :closable="false" :title="result.profit<0?'按当前价格预计亏损':'低于目标利润率'"/>
        <div class="bar">
          <el-button type="primary" :disabled="!rule||!base||form.packaging==null" @click="calculate(false)">试算</el-button>
          <el-button :disabled="!result" @click="calculate(true)">保存本次核价记录</el-button>
          <small>仅记录，不修改商品价格、实际利润或平台数据。</small>
        </div>
      </el-form>
      <h4>最近 100 条记录 · {{xp?'本选品全部规格':'本 SKU 全部仓库'}}</h4>
      <el-table :data="data.history" max-height="250" empty-text="暂无保存记录">
        <el-table-column type="expand"><template #default="{row}">
          <p>{{row.operator}} · 货品 ¥{{row.goodsCost}} · 包装 ¥{{row.packaging}} · 固定费用 ¥{{row.fixedCost}} · 费率 {{row.fee}}% · 目标 {{row.margin}}% · {{roundings[row.rounding]}}</p>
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
        <el-form-item label="目标利润率（%）"><el-input-number v-model="draft.margin" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="平台费率（%）"><el-input-number v-model="draft.fee" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="单件其他固定费用（元）"><el-input-number v-model="draft.fixed" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="舍入方式"><el-select v-model="draft.rounding"><el-option v-for="(label,key) in roundings" :key="key" :label="label" :value="key"/></el-select></el-form-item>
      </div>
      <p>两项比例之和须小于 100%。保存立即生效，已保存的旧核价记录保留原版本。</p>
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
  draft.value=update?{name:r.name,margin:r.margin,fee:r.fee,fixed:r.fixedCost,rounding:r.rounding,previous:r.id}:{fixed:0,rounding:'CENT'}
  editing.value=true
}
function saveRule(){
  return run(async()=>{
    const id=await api<number>('/api/pricing/rules',{method:'POST',body:JSON.stringify(draft.value)})
    editing.value=false
    await load()
    form.value.ruleId=id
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
.grid,.summary{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:0 14px}
.bar{display:flex;flex-wrap:wrap;align-items:center;gap:10px;margin:14px 0}
.summary{padding:18px;background:#eff6ff;border-radius:10px;gap:16px;color:#224260}
.summary b{display:block;font-size:20px;margin-top:6px}
p,small{color:#546579;line-height:1.6;overflow-wrap:anywhere}
</style>
