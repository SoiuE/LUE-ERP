<template>
  <section class="master-page">
    <WarehouseDetail ref="inspector"/>
    <div class="management-head"><div><div class="eyebrow">PRODUCT DATA <span>/</span> WAREHOUSE GOODS</div><h1>仓库货品</h1><p>维护实际采购、存放和拣货的货品主档。此页面不会调整现有 SKU 库存。</p></div><div v-if="canManage"><SalesSpecs ref="sales"/><LegacyCodePreview :items="items" :categories="categories"/><GoodsCategories :items="categories" @changed="refreshCategories"/><el-button type="primary" @click="openCreate">＋ 新增货品</el-button></div></div>
    <div class="master-toolbar"><el-input v-model="q" clearable placeholder="搜索编码、名称、规格或条码" style="max-width:360px" @keyup.enter="search"/><el-select v-model="status" clearable placeholder="全部状态" @change="search"><el-option label="启用" value="ACTIVE"/><el-option label="停用" value="INACTIVE"/></el-select><el-button @click="search">查询</el-button></div>
    <div v-if="canManage" class="master-toolbar">
      <el-checkbox :model-value="!!items.length&&items.every(x=>chosen.has(x.id))" @change="togglePage">本页全选</el-checkbox>
      <el-button :loading="collecting" @click="allMatching">全选查询结果</el-button>
      <el-button type="primary" :disabled="!chosen.size||collecting" @click="labels">打印条码（{{chosen.size}}）</el-button>
      <el-button link @click="chosen.clear()">清空选择</el-button>
    </div>
    <div class="master-toolbar" v-if="canSeeStock||canSeeChildren">
      <el-select v-if="canSeeStock" v-model="stockWarehouse" :disabled="loading" @change="load" style="width:210px" placeholder="选择仓库">
        <el-option v-for="wh in warehouses" :key="wh.id" :value="wh.id" :label="wh.name"/>
      </el-select>
      <el-button v-if="canSeeChildren" :disabled="!items.length||loading" @click="expanded=expanded.length===items.length?[]:items.map(x=>x.id)">{{expanded.length&&expanded.length===items.length?'收起本页':'展开本页全部 SKU'}}</el-button>
      <small v-if="canSeeStock">可用数量为日常区和备货区良品扣除未交接拣货占用</small>
    </div>
    <WarehouseTable :expanded-ids="canSeeChildren?expanded:undefined" @expanded="expanded=$event" name="items" :user-id="props.user?.id" :data="items" :loading="loading" empty="暂无仓库货品"
      identity="货品编码" :columns="['主图', '货品编码', '品类', '货品名称', '规格', '单位', '默认供应商', '参考采购价（人民币）', '状态', ...(canViewLocations ? ['库位'] : []), ...(canViewImages ? ['图片'] : []), ...(canManage ? ['操作'] : [])]" :total="total" :page="page" @paginate="paginate"
      v-slot="{ shown, width, pin }">
      <el-table-column v-if="canSeeChildren" type="expand">
        <template #default="{row}">
          <div style="padding:10px 32px;background:#f5f8fc">
            <el-table :data="childrenByGoods.get(row.id)||[]" empty-text="暂无生效的内部 SKU 组成" size="small">
              <el-table-column prop="internalSku" label="内部 SKU" min-width="170"/>
              <el-table-column prop="specification" label="销售规格" min-width="115"/>
              <el-table-column label="组成采购价（元）" min-width="170"><template #default="{row:sku}">{{sku.compositionPrice??'—'}} {{sku.priceBasis}}</template></el-table-column>
              <el-table-column v-if="user?.permissions.includes('master.mappings.view')" label="店铺 / 平台 SKU" min-width="240">
                <template #default="{row:sku}"><div v-for="shop in sku.shops" :key="shop.shopName+shop.platformSku">{{shop.shopName}} · {{shop.platformSku}}</div><span v-if="!sku.shops?.length">—</span></template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="canSeeStock" label="可用数量" width="115">
        <template #default="{row}">{{stockWarehouse&&!loading?(stock.get(row.id)??0):'—'}}</template>
      </el-table-column>
      <el-table-column v-if="canManage" label="标签" width="105">
        <template #default="{row}"><el-checkbox :model-value="chosen.has(row.id)" @change="toggle(row)">{{row.printedAt?'已打印':'未打印'}}</el-checkbox></template>
      </el-table-column>
      <el-table-column v-if="shown('主图')" label="主图" :width="width('主图', 80)"><template #default="s"><ProductReferenceImage :reference="goodsImages.get(s.row.id)" :label="s.row.goodsCode" /></template></el-table-column>
      <el-table-column v-if="shown('货品编码')" :fixed="pin ? 'left' : false" prop="goodsCode" label="货品编码" :min-width="width('货品编码', 140)"><template #default="{row}"><el-button link type="primary" @click="canSeeChildren?toggleChildren(row.id):inspectGoods(row)">{{ row.goodsCode }}</el-button>
      <el-button v-if="canSeeChildren" link @click="inspectGoods(row)">详情</el-button></template></el-table-column>
      <el-table-column v-if="shown('品类')" label="品类" :min-width="width('品类',110)"><template #default="{row}">{{row.categoryName||'未归类'}}</template></el-table-column>
      <el-table-column v-if="shown('货品名称')" prop="goodsName" label="货品名称" :min-width="width('货品名称', 180)"/>
      <el-table-column v-if="shown('规格')" prop="specification" label="规格" :min-width="width('规格', 140)"/>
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
    </el-form-item><el-form-item v-else label="货品编码" required><el-input v-model="form.goodsCode" :disabled="!!categoryId" maxlength="100"/></el-form-item></el-col><el-col :span="12"><el-form-item label="货品名称" required><el-input v-model="form.goodsName" maxlength="255"/></el-form-item></el-col><el-col :span="12"><el-form-item label="规格"><el-input v-model="form.specification" maxlength="255"/></el-form-item></el-col><el-col :span="12"><el-form-item label="条码"><el-input v-model="form.barcode" placeholder="留空使用货品编码" maxlength="100"/></el-form-item></el-col><el-col :span="12"><el-form-item label="单位" required><el-input v-model="form.unit" maxlength="32" placeholder="个、套、米等"/></el-form-item></el-col><el-col :span="12"><el-form-item label="默认供应商"><el-select v-model="form.defaultSupplierId" clearable filterable style="width:100%"><el-option v-for="s in suppliers" :key="s.id" :label="`${s.supplierName} · ${s.supplierCode}`" :value="s.id"/></el-select></el-form-item></el-col><el-col :span="12"><el-form-item label="参考采购价（人民币）"><el-input-number v-model="form.referencePurchasePrice" :min="0" :precision="4" :step="0.01" style="width:100%"/></el-form-item></el-col><el-col :span="12"><el-form-item label="状态"><el-select v-model="form.status" style="width:100%"><el-option label="启用" value="ACTIVE"/><el-option label="停用" value="INACTIVE"/></el-select></el-form-item></el-col><el-col :span="24"><el-form-item label="备注"><el-input v-model="form.note" type="textarea" maxlength="1000"/></el-form-item></el-col></el-row></el-form><template #footer><el-button @click="visible=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template></el-dialog>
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
import JsBarcode from 'jsbarcode'
const chosen=reactive(new Map<number,Item>())
const collecting=ref(false)
function toggle(row:Item){if(chosen.has(row.id))chosen.delete(row.id);else chosen.set(row.id,row)}
function togglePage(on:any){for(const row of items.value)if(on)chosen.set(row.id,row);else chosen.delete(row.id)}
async function allMatching(){
  collecting.value=true
  try{
    const params=new URLSearchParams({pageSize:'100',q:q.value.trim(),status:status.value||''})
    const batch=new Map<number,Item>()
    for(let n=1;n<=10;n++){
      params.set('page',String(n))
      const res=await api<{items:Item[],total:number}>('/api/warehouse-goods?'+params)
      if(res.total>1000)throw Error('每批最多 1000 种货品，请缩小查询范围')
      res.items.forEach(x=>batch.set(x.id,x))
      if(n*100>=res.total){
        if(batch.size!==res.total)throw Error('列表有变化，请重新选择')
        chosen.clear()
        batch.forEach(x=>chosen.set(x.id,x))
        return
      }
    }
  }catch(e){ElMessage.error((e as Error).message)}finally{collecting.value=false}
}
async function labels(){
  const rows=[...chosen.values()]
  if(rows.length>1000)return ElMessage.warning('每批最多 1000 种货品')
  const doc=document.implementation.createHTMLDocument('仓库货品条码')
  const style=doc.createElement('style')
  style.textContent='@page{size:60mm 40mm;margin:0}body{margin:0}section{width:60mm;height:39mm;box-sizing:border-box;padding:3mm;text-align:center;font:12px sans-serif;overflow:hidden;break-inside:avoid}section+section{break-before:page}svg{display:block;width:100%;height:23mm}div{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}'
  doc.head.append(style)
  for(const x of rows){
    const section=doc.createElement('section'),name=doc.createElement('div')
    name.textContent=x.goodsCode+' · '+x.goodsName
    const svg=document.createElementNS('http://www.w3.org/2000/svg','svg')
    try{JsBarcode(svg,x.barcode||x.goodsCode,{format:'CODE128',width:2,height:66,fontSize:18})}
    catch{return ElMessage.error(x.goodsCode+' 的条码无法编码为 CODE128，请核对')}
    section.append(name,svg)
    doc.body.append(section)
  }
  const link=document.createElement('a')
  link.href=URL.createObjectURL(new Blob(['<!doctype html><meta charset="utf-8">',doc.documentElement.outerHTML],{type:'text/html;charset=utf-8'}))
  link.download='货品条码-'+Date.now()+'.html'
  link.click()
  setTimeout(()=>URL.revokeObjectURL(link.href),60000)
  try{
    await ElMessageBox.confirm('已生成 '+rows.length+' 张标签。打开下载的 HTML 文件，按 Ctrl+P 打印（60×40 mm）。请核对实物，全部成功后再确认。','确认本批打印结果',{confirmButtonText:'全部打印成功',cancelButtonText:'暂不标记',closeOnClickModal:false})
    await api('/api/warehouse-goods/confirm-labels',{method:'POST',body:JSON.stringify(rows.map(({id,goodsCode,barcode})=>({id,goodsCode,barcode:barcode||goodsCode})))})
    chosen.clear()
    await load()
    ElMessage.success('已记录打印成功')
  }catch(e){if(e instanceof Error)ElMessage.error(e.message)}
}
type Item={id:number;printedAt?:string;categoryId?:number;categoryName?:string;generation?:number;displayCode?:string;goodsCode:string;goodsName:string;specification?:string;barcode?:string;unit:string;defaultSupplierId?:number;supplierName?:string;referencePurchasePrice:number;status:string;note?:string}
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
const canSeeStock=computed(()=>props.user?.permissions.includes('warehouse.location_stock.view'))
const canSeeChildren=computed(()=>['master.skus.view','master.compositions.view'].every(x=>props.user?.permissions.includes(x)))
const expanded=ref<number[]>([]),warehouses=ref<{id:number;name:string}[]>([]),stockWarehouse=ref<number>()
const childrenByGoods=ref(new Map<number,any[]>()),stock=ref(new Map<number,number>())
function toggleChildren(id:number){expanded.value=expanded.value.includes(id)?expanded.value.filter(x=>x!==id):[...expanded.value,id]}
async function load(){const request=++requestId;loading.value=true;try{const p=new URLSearchParams({page:String(page.value),pageSize:String(pageSize.value)});if(q.value.trim())p.set('q',q.value.trim());if(status.value)p.set('status',status.value);const r=await api<{items:Item[];total:number}>(`/api/warehouse-goods?${p}`);if(request!==requestId)return;const info=r.items.length&&(canSeeStock.value||canSeeChildren.value)?await api<any>('/api/warehouse-goods/overview',{method:'POST',body:JSON.stringify({ids:r.items.map(x=>x.id),warehouseId:stockWarehouse.value})}):{}
  if(request!==requestId)return
  if(info.warehouses){warehouses.value=info.warehouses;stockWarehouse.value=info.warehouseId}
  stock.value=new Map((info.stock||[]).map((x:any)=>[x.goodsId,x.qty]))
  const grouped=new Map<number,any[]>()
  for(const child of info.children||[]){
    if(!grouped.has(child.goodsId))grouped.set(child.goodsId,[])
    grouped.get(child.goodsId)!.push(child)
  }
  childrenByGoods.value=grouped
  expanded.value=[]
  items.value=r.items;total.value=r.total;void goodsImages.load(r.items.map(item=>item.id))}catch(e){if(request===requestId){items.value=[];total.value=0;stockWarehouse.value=undefined}if(request===requestId)ElMessage.error(e instanceof Error?e.message:'读取货品失败')}finally{if(request===requestId)loading.value=false}}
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
