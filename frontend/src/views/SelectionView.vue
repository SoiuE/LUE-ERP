<template>
  <section class="master-page">
    <div class="management-head">
      <div><div class="eyebrow">PRODUCT DATA <span>/</span> SELECTION</div>
        <h1>选品中心</h1><p>从采购链接建立候选记录。提交待审只保留 XP 编号，不生成货品、SKU 或库存。</p>
      </div>
      <el-button v-if="edit" type="primary" @click="importing=true;results=[];links=''">＋ 录入链接</el-button>
    </div>
    <div class="master-toolbar">
      <el-radio-group v-model="status" @change="search">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="DRAFT">草稿</el-radio-button>
        <el-radio-button value="READY">待审核</el-radio-button>
      </el-radio-group>
      <el-input v-model="q" clearable maxlength="300" style="max-width:400px" placeholder="XP 编号、商品 ID、标题、品类或负责人" @clear="search" @keyup.enter="search"/>
      <el-button @click="search">查询</el-button>
    </div>
    <el-table :data="rows" v-loading="loading" empty-text="暂无符合条件的选品" stripe max-height="calc(100vh - 310px)">
      <el-table-column label="选品编号" width="138" fixed><template #default="{row}">
        <el-button link type="primary" @click="open(row)">{{row.code}}</el-button>
      </template></el-table-column>
      <el-table-column label="商品 / 来源" min-width="235"><template #default="{row}">
        <strong>{{row.title||'待补充标题'}}</strong><div class="en">{{row.englishTitle}}</div>
        <a :href="row.url" target="_blank" rel="noopener noreferrer">{{source(row)}} ↗</a>
      </template></el-table-column>
      <el-table-column label="品类" prop="category" min-width="110"/>
      <el-table-column label="采购规格" prop="specification" min-width="140" show-overflow-tooltip/>
      <el-table-column label="采购价（元）" min-width="115"><template #default="{row}">{{row.price??'—'}}</template></el-table-column>
      <el-table-column label="负责人" prop="owner" width="110"/>
      <el-table-column label="状态" width="100"><template #default="{row}">
        <el-tag :type="row.status==='READY'?'warning':'info'">{{row.status==='READY'?'待审核':'草稿'}}</el-tag>
      </template></el-table-column>
      <el-table-column label="更新日期" width="128"><template #default="{row}">{{row.updatedAt?.slice(0,10)}}</template></el-table-column>
      <el-table-column label="操作" width="85" fixed="right"><template #default="{row}">
        <el-button link type="primary" @click="open(row)">{{edit&&row.status==='DRAFT'?'编辑':'查看'}}</el-button>
      </template></el-table-column>
    </el-table>
    <el-pagination layout="total, prev, pager, next" :current-page="page" :total="total" :page-size="30" @current-change="load"/>
    <el-dialog v-model="importing" title="录入采购链接" width="min(720px,94vw)" :close-on-click-modal="false">
      <p>每行一条完整链接，最多 100 条。重复链接返回已有编号，短链接请先展开。</p>
      <el-input v-model="links" type="textarea" :rows="6" placeholder="https://detail.1688.com/offer/..." :disabled="busy"/>
      <template v-if="results.length">
        <p>新增 {{count('新增')}} 条 · 已存在 {{count('已存在')}} 条 · 无效 {{count('无效链接')}} 条</p>
        <el-table :data="results" max-height="240">
          <el-table-column prop="line" label="行" width="55"/>
          <el-table-column prop="state" label="结果" width="105"/>
          <el-table-column prop="url" label="链接" show-overflow-tooltip/>
          <el-table-column label="查看记录" width="130"><template #default="{row}">
            <el-button v-if="row.code" link type="primary" @click="locate(row.code)">{{row.code}}</el-button>
          </template></el-table-column>
        </el-table>
      </template>
      <template #footer><el-button @click="importing=false">关闭</el-button>
        <el-button type="primary" :loading="busy" :disabled="!links.trim()" @click="add">查重并录入</el-button></template>
    </el-dialog>
    <el-drawer v-model="drawer" size="min(600px,96vw)" :title="draft.code+' · 选品资料'" :close-on-click-modal="false">
      <a v-if="draft.url" :href="draft.url" target="_blank" rel="noopener noreferrer">打开采购来源 · {{source(draft)}} ↗</a>
      <el-form label-position="top" :disabled="!edit||busy||draft.status==='READY'" style="margin-top:20px">
        <el-form-item label="中文标题"><el-input v-model="draft.title" maxlength="300"/></el-form-item>
        <el-form-item label="英文标题"><el-input v-model="draft.englishTitle" type="textarea" maxlength="500"/></el-form-item>
        <el-form-item label="货品品类"><el-select v-model="draft.categoryId" filterable clearable>
          <el-option v-for="g in categories" :key="g.id" :value="g.id" :label="g.code+' · '+g.name"/>
        </el-select></el-form-item>
        <el-form-item label="采购规格"><el-input v-model="draft.specification" maxlength="300" placeholder="例如 500 贴 / 卷"/></el-form-item>
        <el-form-item label="采购单价（元）"><el-input-number v-model="draft.price" :precision="4" :min="0" :controls="false"/></el-form-item>
        <el-form-item label="备注"><el-input v-model="draft.notes" type="textarea" :rows="4" maxlength="1000" show-word-limit/></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawer=false">关闭</el-button>
        <template v-if="edit && draft.status==='DRAFT'">
          <el-button :disabled="busy" @click="save('SAVE')">保存草稿</el-button>
          <el-button type="primary" :loading="busy" @click="save('SUBMIT')">保存并提交待审</el-button>
        </template>
        <el-button v-else-if="edit" :loading="busy" @click="save('WITHDRAW')">撤回为草稿</el-button>
      </template>
    </el-drawer>
  </section>
</template>
<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {ElMessage} from 'element-plus'
import {api,type AuthUser} from '../api'
const props=defineProps<{user?:AuthUser}>()
const edit=computed(()=>props.user?.permissions.includes('selection.edit'))
const q=ref(''),status=ref(''),page=ref(1),total=ref(0),loading=ref(false),busy=ref(false)
const rows=ref<any[]>([]),categories=ref<any[]>([]),results=ref<any[]>([])
const importing=ref(false),drawer=ref(false),links=ref(''),draft=ref<any>({})
const source=(r:any)=>r.sourceKey.startsWith('url:')?new URL(r.url).hostname:r.sourceKey
const count=(state:string)=>results.value.filter(r=>r.state===state).length
let request=0
async function load(n=1){
  const seq=++request
  loading.value=true
  try{
    const res=await api<any>('/api/selection?'+new URLSearchParams({page:String(n),q:q.value,status:status.value}))
    if(seq!==request)return
    if(n>1&&!res.items.length){await load(1);return}
    page.value=n;rows.value=res.items;total.value=res.total;categories.value=res.categories
  }catch(e){ElMessage.error((e as Error).message)}
  finally{if(seq===request)loading.value=false}
}
function search(){void load(1)}
onMounted(search)
function locate(code:string){importing.value=false;q.value=code;status.value='';search()}
function open(row:any){draft.value={...row};drawer.value=true}
async function add(){
  if(busy.value)return
  busy.value=true
  try{
    const body=JSON.stringify({links:links.value.trim().split('\n')})
    results.value=(await api<any>('/api/selection',{method:'POST',body})).items
    q.value=status.value=''
    await load()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function save(action:string){
  if(busy.value)return
  busy.value=true
  try{
    const {id,revision,title,englishTitle,categoryId,specification,price,notes}=draft.value
    await api('/api/selection/'+id,{method:'POST',body:JSON.stringify({revision,title,englishTitle,categoryId,specification,price,notes,action})})
    drawer.value=false
    ElMessage.success(action==='SUBMIT'?'已提交待审':action==='SAVE'?'草稿已保存':'已撤回')
    await load(page.value)
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
<style scoped>
a{color:var(--el-color-primary);text-decoration:none;font-size:13px}
.en{color:var(--el-text-color-secondary);font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.el-pagination{margin-top:16px;justify-content:flex-end}
</style>
