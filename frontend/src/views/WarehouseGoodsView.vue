<template>
  <section class="master-page">
    <WarehouseDetail ref="inspector"/>
    <div class="management-head"><div><div class="eyebrow">PRODUCT DATA <span>/</span> WAREHOUSE GOODS</div><h1>仓库货品</h1><p>维护实际采购、存放和拣货的货品主档。此页面不会调整现有 SKU 库存。</p></div><div v-if="canManage"><SalesSpecs ref="sales"/><LegacyCodePreview :items="items" :categories="categories"/><GoodsCategories :items="categories" @changed="refreshCategories"/><el-button type="primary" @click="openCreate">＋ 新增货品</el-button></div></div>
    <div class="master-toolbar"><el-input v-model="q" clearable placeholder="搜索编码、名称、规格或条码" style="max-width:360px" @keyup.enter="search"/><el-select v-model="status" clearable placeholder="全部状态" @change="search"><el-option label="启用" value="ACTIVE"/><el-option label="停用" value="INACTIVE"/></el-select><el-button @click="search">查询</el-button></div>
    <WarehouseTable name="items" :user-id="props.user?.id" :data="items" :loading="loading" empty="暂无仓库货品"
      identity="货品编码" :columns="['主图', '货品编码', '品类', '货品名称', '规格', '条码', '单位', '默认供应商', '参考采购价（人民币）', '状态', ...(canViewLocations ? ['库位'] : []), ...(canViewImages ? ['图片'] : []), ...(canManage ? ['操作'] : [])]" :total="total" :page="page" @paginate="paginate"
      v-slot="{ shown, width, pin }">
      <el-table-column v-if="shown('主图')" label="主图" :width="width('主图', 80)"><template #default="s"><ProductReferenceImage :reference="goodsImages.get(s.row.id)" :label="s.row.goodsCode" /></template></el-table-column>
      <el-table-column v-if="shown('货品编码')" :fixed="pin ? 'left' : false" prop="goodsCode" label="货品编码" :min-width="width('货品编码', 140)"><template #default="{row}"><el-button link type="primary" @click="inspectGoods(row)">{{ row.goodsCode }}</el-button></template></el-table-column>
      <el-table-column v-if="shown('品类')" label="品类" :min-width="width('品类',110)"><template #default="{row}">{{row.categoryName||'未归类'}}</template></el-table-column>
      <el-table-column v-if="shown('货品名称')" prop="goodsName" label="货品名称" :min-width="width('货品名称', 180)"/>
      <el-table-column v-if="shown('规格')" prop="specification" label="规格" :min-width="width('规格', 140)"/>
      <el-table-column v-if="shown('条码')" prop="barcode" label="条码" :min-width="width('条码', 130)"/>
      <el-table-column v-if="shown('单位')" prop="unit" label="单位" :width="width('单位', 85)"/>
      <el-table-column v-if="shown('默认供应商')" prop="supplierName" label="默认供应商" :min-width="width('默认供应商', 130)"/>
      <el-table-column v-if="shown('参考采购价（人民币）')" prop="referencePurchasePrice" label="参考采购价（人民币）" :width="width('参考采购价（人民币）', 170)"><template #default="s">{{ Number(s.row.referencePurchasePrice||0).toFixed(4) }}</template></el-table-column>
      <el-table-column v-if="shown('状态')" label="状态" :width="width('状态', 90)"><template #default="s"><el-tag :type="s.row.status==='ACTIVE'?'success':'info'">{{ s.row.status==='ACTIVE'?'启用':'停用' }}</el-tag></template></el-table-column>
      <el-table-column v-if="canViewLocations && shown('库位')" label="库位" :width="width('库位', 80)"><template #default="s"><el-button v-if="canViewLocations" link type="primary" @click="router.push({path:'/warehouse-locations',query:{goodsId:s.row.id}})">查看</el-button></template></el-table-column>
      <el-table-column v-if="canViewImages && shown('图片')" label="图片" :width="width('图片', 90)"><template #default="s"><el-button link type="primary" @click="imageGoods=s.row">多图</el-button></template></el-table-column>
      <el-table-column v-if="canManage && shown('操作')" :fixed="pin ? 'right' : false" label="操作" :width="width('操作', 185)"><template #default="s"><el-button link type="primary" @click="openEdit(s.row)">编辑</el-button><el-button link type="primary" v-if="canGenerate && s.row.categoryId && s.row.status==='ACTIVE'" @click="sales?.open(s.row)">生成SKU</el-button><el-button v-if="s.row.status==='ACTIVE'" link type="warning" @click="deactivate(s.row)">停用</el-button></template></el-table-column>
    </WarehouseTable>
    <el-dialog v-model="imageVisible" :title="`货品图片 · ${imageGoods?.goodsCode || ''} · ${imageGoods?.goodsName || ''} · ${imageGoods?.specification || '无规格'}`" width="min(1000px, calc(100vw - 24px))" destroy-on-close><ImageManager v-if="imageGoods" object-type="WAREHOUSE_GOODS" :object-id="imageGoods.id" :can-manage="canManageImages" /></el-dialog>
    <el-dialog v-model="visible" :title="editingId?'编辑仓库货品':'新增仓库货品'" width="min(680px, calc(100vw - 32px))"><el-form :model="form" label-position="top"><el-row :gutter="16"><el-col :span="12"><el-form-item v-if="!editingId" label="货品品类" required>
      <el-select v-model="categoryId" placeholder="选择品类，保存时发号" style="width:100%">
        <el-option v-for="c in categories.filter(c=>c.enabled)" :key="c.id" :value="c.id" :label="c.code+' · '+c.name"/>
      </el-select>
      <small v-if="selectedCategory">保存后生成 {{selectedCategory.code}}-{{String(selectedCategory.nextNumber).padStart(4,'0')}} 起的首个可用编号</small>
    </el-form-item><el-form-item v-else label="货品编码" required><el-input v-model="form.goodsCode" :disabled="!!categoryId" maxlength="100"/></el-form-item></el-col><el-col :span="12"><el-form-item label="货品名称" required><el-input v-model="form.goodsName" maxlength="255"/></el-form-item></el-col><el-col :span="12"><el-form-item label="规格"><el-input v-model="form.specification" maxlength="255"/></el-form-item></el-col><el-col :span="12"><el-form-item label="条码"><el-input v-model="form.barcode" maxlength="100"/></el-form-item></el-col><el-col :span="12"><el-form-item label="单位" required><el-input v-model="form.unit" maxlength="32" placeholder="个、套、米等"/></el-form-item></el-col><el-col :span="12"><el-form-item label="默认供应商"><el-select v-model="form.defaultSupplierId" clearable filterable style="width:100%"><el-option v-for="s in suppliers" :key="s.id" :label="`${s.supplierName} · ${s.supplierCode}`" :value="s.id"/></el-select></el-form-item></el-col><el-col :span="12"><el-form-item label="参考采购价（人民币）"><el-input-number v-model="form.referencePurchasePrice" :min="0" :precision="4" :step="0.01" style="width:100%"/></el-form-item></el-col><el-col :span="12"><el-form-item label="状态"><el-select v-model="form.status" style="width:100%"><el-option label="启用" value="ACTIVE"/><el-option label="停用" value="INACTIVE"/></el-select></el-form-item></el-col><el-col :span="24"><el-form-item label="备注"><el-input v-model="form.note" type="textarea" maxlength="1000"/></el-form-item></el-col></el-row></el-form><template #footer><el-button @click="visible=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template></el-dialog>
  </section>
</template>
<script setup lang="ts">
import LegacyCodePreview from '../components/LegacyCodePreview.vue'
import SalesSpecs from '../components/SalesSpecs.vue'
import GoodsCategories from '../components/GoodsCategories.vue'
import WarehouseDetail from '../components/WarehouseDetail.vue'
const inspector=ref<InstanceType<typeof WarehouseDetail>>()
function inspectGoods(row:Item){
  inspector.value?.show('仓库货品详情',{
    货品编码:row.goodsCode,品类:row.categoryName,展示码:row.displayCode,代次:row.generation,货品名称:row.goodsName,规格:row.specification,条码:row.barcode,
    单位:row.unit,默认供应商:row.supplierName,'参考采购价（元）':row.referencePurchasePrice,
    状态:row.status==='ACTIVE'?'启用':'停用',备注:row.note
  })
}

import WarehouseTable from '../components/WarehouseTable.vue'
import { computed,onMounted,reactive,ref,watch } from 'vue'
import { ElMessage,ElMessageBox } from 'element-plus'
import { useRoute,useRouter } from 'vue-router'
import { api,type AuthUser } from '../api'
import ImageManager from '../components/ImageManager.vue'
import ProductReferenceImage from '../components/ProductReferenceImage.vue'
import { useProductReferences } from '../utils/productReferences'
const goodsImages=useProductReferences('WAREHOUSE_GOODS')
const sales=ref<InstanceType<typeof SalesSpecs>>()
const canGenerate=computed(()=>['master.skus.view','master.compositions.view','button.compositions.manage','master.shops.view','master.mappings.view','master.data.manage'].every(p=>props.user?.permissions.includes(p)))
const props=defineProps<{user?:AuthUser}>();const router=useRouter(),route=useRoute();const canManage=computed(()=>props.user?.permissions.includes('button.goods.manage')??false),canViewLocations=computed(()=>props.user?.permissions.includes('warehouse.locations.view')??false),canViewImages=computed(()=>props.user?.permissions.includes('menu.images')??false),canManageImages=computed(()=>props.user?.permissions.includes('button.images.manage')??false)
type Category={id:number;code:string;name:string;enabled:boolean|number;issued:number;nextNumber:number}
const categories=ref<Category[]>([]),categoryId=ref<number>(),requestKey=ref('')
const selectedCategory=computed(()=>categories.value.find(c=>c.id===categoryId.value))
async function loadCategories(){
  try{categories.value=(await api<{items:Category[]}>('/api/warehouse-goods/categories')).items}
  catch(e){ElMessage.error(e instanceof Error?e.message:'品类读取失败')}
}
function refreshCategories(){void loadCategories();void load()}
type Item={id:number;categoryId?:number;categoryName?:string;generation?:number;displayCode?:string;goodsCode:string;goodsName:string;specification?:string;barcode?:string;unit:string;defaultSupplierId?:number;supplierName?:string;referencePurchasePrice:number;status:string;note?:string}
const items=ref<Item[]>([]),suppliers=ref<{id:number;supplierCode:string;supplierName:string}[]>([]),q=ref(''),status=ref(''),page=ref(1),pageSize=ref(20),total=ref(0),loading=ref(false),visible=ref(false),saving=ref(false),editingId=ref<number>()
const imageGoods=ref<Item>(),imageVisible=computed({get:()=>!!imageGoods.value,set:value=>{if(!value)imageGoods.value=undefined}})
const blank=()=>({goodsCode:'',goodsName:'',specification:'',barcode:'',unit:'个',defaultSupplierId:undefined as number|undefined,referencePurchasePrice:0,status:'ACTIVE',note:''});const form=reactive(blank())
onMounted(()=>{started=true;if(route.query.q)q.value=String(route.query.q);load()})
watch(canManage,allowed=>{if(allowed){void loadSuppliers();void loadCategories()}else suppliers.value=[]},{immediate:true})
let requestId=0
function paginate(next:number,size:number){
  if(page.value===next && pageSize.value===size) return
  page.value=next
  pageSize.value=size
  if(started) void load()
}
let started=false
async function load(){const request=++requestId;loading.value=true;try{const p=new URLSearchParams({page:String(page.value),pageSize:String(pageSize.value)});if(q.value.trim())p.set('q',q.value.trim());if(status.value)p.set('status',status.value);const r=await api<{items:Item[];total:number}>(`/api/warehouse-goods?${p}`);if(request!==requestId)return;items.value=r.items;total.value=r.total;void goodsImages.load(r.items.map(item=>item.id))}catch(e){if(request===requestId)ElMessage.error(e instanceof Error?e.message:'读取货品失败')}finally{if(request===requestId)loading.value=false}}
async function loadSuppliers(){try{suppliers.value=(await api<{suppliers:typeof suppliers.value}>('/api/warehouse-goods/lookups')).suppliers}catch(e){ElMessage.error(e instanceof Error?e.message:'供应商列表读取失败')}}
function search(){page.value=1;load()}
function openCreate(){
  categoryId.value=undefined
  requestKey.value=Array.from(crypto.getRandomValues(new Uint8Array(16)),n=>n.toString(16).padStart(2,'0')).join('')
  editingId.value=undefined;Object.assign(form,blank());visible.value=true}
function openEdit(row:Item){categoryId.value=row.categoryId;editingId.value=row.id;Object.assign(form,{...blank(),...row});visible.value=true}
async function save(){
  if(saving.value)return
  if((editingId.value?!form.goodsCode.trim():!categoryId.value)||!form.goodsName.trim()||!form.unit.trim()){
    ElMessage.warning('请填写品类或编码、名称和单位');return
  }
  saving.value=true
  try{
    const edit=!!editingId.value
    const url='/api/warehouse-goods'+(edit?'/'+editingId.value:'')
    const body=edit?form:{...form,categoryId:categoryId.value,requestKey:requestKey.value}
    const result=await api<{goodsCode?:string}>(url,{method:edit?'PUT':'POST',body:JSON.stringify(body)})
    ElMessage.success(edit?'货品已更新':'货品已创建 · '+result.goodsCode)
    visible.value=false
    refreshCategories()
  }catch(e){ElMessage.error(e instanceof Error?e.message:'保存货品失败')}
  finally{saving.value=false}
}
async function deactivate(row:Item){try{await ElMessageBox.confirm(`停用“${row.goodsCode} · ${row.goodsName}”？既有组成清单仍保留引用。`,'停用仓库货品',{type:'warning'});await api(`/api/warehouse-goods/${row.id}/deactivate`,{method:'POST'});ElMessage.success('货品已停用');await load()}catch(e){if(e!=='cancel'&&e!=='close')ElMessage.error(e instanceof Error?e.message:'停用货品失败')}}
</script>
