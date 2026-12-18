<template>
  <section class="master-page">
    <WarehouseDetail ref="inspector"/>
    <div class="management-head"><div><div class="eyebrow">WAREHOUSE <span>/</span> LOCATIONS</div><h1>{{ initialTab==='stock'?'货品库位库存':'仓库库位' }}</h1><p>库位余额按仓库货品记录；未建账表示该货品尚无库位库存记录。</p></div></div>
    <div class="master-toolbar">
      <el-select v-model="warehouseId" placeholder="选择仓库" style="width:220px" @change="refresh"><el-option v-for="w in warehouses" :key="w.id" :label="`${w.warehouseName} · ${w.warehouseCode}`" :value="w.id"/></el-select>
      <el-select v-model="goodsId" clearable filterable placeholder="全部仓库货品" style="width:250px" @change="refresh"><el-option v-for="g in goods" :key="g.id" :label="`${g.goodsCode} · ${g.goodsName}`" :value="g.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(g.id)" :label="g.goodsCode"/><span>{{ g.goodsCode }} · {{ g.goodsName }}<small>{{ g.specification||'无规格' }} · {{ g.unit }}</small></span></div></el-option></el-select>
      <LocationSelect v-model="locationId" :locations="allLocations" clearable placeholder="全部库位" style="width:220px" @change="loadStock"/>
      <el-button @click="refresh">查询</el-button>
    </div>
    <el-tabs v-model="tab" @tab-change="refresh">
      <el-tab-pane label="库位档案" name="locations" v-if="canViewLocations">
        <div class="master-toolbar"><el-input v-model="locationQuery" clearable placeholder="搜索仓库、区域、货架、层、位或编码" style="max-width:320px" @keyup.enter="loadLocations"/><el-button @click="loadLocations">筛选</el-button><CapacityPlanner v-if="canViewStock" :manage="canManage" :warehouse-id="warehouseId" :locations="allLocations" :goods="goods" @changed="refresh"/><ReserveShelf :manage="canManage && canViewStock" :warehouse-id="warehouseId" @changed="refresh"/><RackPlanner v-if="canManage" :warehouse-id="warehouseId" @changed="refresh"/><el-button v-if="canManage" @click="openNode">新增区域 / 货架 / 层</el-button><el-button v-if="canManage" type="primary" @click="openLocation()">新增库位</el-button></div>
        <el-alert v-if="reviewCount" :closable="false" type="warning" style="margin-bottom:10px">
          当前列表有 {{reviewCount}} 个旧库位的区域或类型待核查，已暂停正常拣货。
          <el-button link type="primary" @click="onlyReview=!onlyReview">{{onlyReview?'显示全部':'只看待核查'}}</el-button>
        </el-alert>
        <WarehouseTable name="locations" :user-id="props.user?.id" :data="onlyReview && reviewCount ? locations.filter(x=>x.binUse==='REVIEW') : locations" :loading="loading" empty="暂无库位"
      identity="库位编码" :columns="['库位编码', '区域', '货架编码', '层 / 格', '绑定货品', '库存 / 容量', '状态', ...(canManage ? ['操作'] : [])]"
      v-slot="{ shown, width, pin }">
      <el-table-column :fixed="pin ? 'left' : false" label="库位编码" prop="locationCode" :min-width="width('库位编码', 155)"><template #default="{row}">
        <el-button link type="primary" style="font-weight:700;font-size:15px;white-space:normal;overflow-wrap:anywhere" @click="inspectLocation(row)">{{row.locationCode}}</el-button>
        <el-tag v-if="row.binUse==='REVIEW'" type="warning" size="small">待核查</el-tag>
        <el-tag v-if="!row.scanCode || row.scanCode!==row.locationCode" type="info" size="small">{{row.scanCode?'自定义扫码':'缺扫码'}}</el-tag>
      </template></el-table-column>
      <el-table-column v-if="shown('区域')" label="区域" prop="areaName" :min-width="width('区域',130)"/>
      <el-table-column v-if="shown('货架编码')" label="货架编码" prop="shelfCode" :min-width="width('货架编码', 115)"/>
      <el-table-column v-if="shown('层 / 格')" label="层 / 格" :width="width('层 / 格',95)"><template #default="{row}">{{ row.levelCode }} / {{ row.slotCode }}</template></el-table-column>
      <el-table-column v-if="shown('绑定货品')" label="绑定货品" :min-width="width('绑定货品',130)"><template #default="{row}">{{ row.assignedCodes || '—' }}</template></el-table-column>
      <el-table-column v-if="shown('库存 / 容量')" label="库存 / 容量" :min-width="width('库存 / 容量',130)"><template #default="{row}">{{ row.physicalQty ?? '—' }} / {{row.capacityQty??'未设置'}}</template></el-table-column>
      <el-table-column v-if="shown('状态')" label="状态" :width="width('状态', 90)"><template #default="s"><el-tag :type="s.row.status==='ACTIVE'?'success':'info'">{{ s.row.status==='ACTIVE'?'启用':'停用' }}</el-tag></template></el-table-column>
      <el-table-column v-if="canManage && shown('操作')" :fixed="pin ? 'right' : false" label="操作" :width="width('操作', 180)"><template #default="s"><el-button link type="primary" @click="openLocation(s.row)">编辑</el-button><el-button v-if="s.row.status==='ACTIVE'" link type="warning" @click="changeStatus(s.row,false)">停用</el-button><el-button v-else link type="success" @click="changeStatus(s.row,true)">启用</el-button></template></el-table-column>
    </WarehouseTable>
      </el-tab-pane>
      <el-tab-pane label="货品位点绑定" name="assignments" v-if="canViewLocations"><div class="master-toolbar"><el-button v-if="canManage" type="primary" @click="assignmentDialog=true">绑定货品与库位</el-button><span>同一货品可绑定多个位；每仓最多一个启用的主拣货位。</span></div><WarehouseTable name="assignments" :user-id="props.user?.id" :data="assignments" :loading="loading" empty="暂无货品位点绑定"
      identity="货品" :columns="['参考图', '货品', '名称', '具体位置', '用途', '状态', ...(canManage ? ['操作'] : [])]"
      v-slot="{ shown, width, pin }">
      <el-table-column v-if="shown('参考图')" label="参考图" :width="width('参考图', 76)"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.warehouseGoodsId)" :label="row.goodsCode" /></template></el-table-column>
      <el-table-column v-if="shown('货品')" :fixed="pin ? 'left' : false" prop="goodsCode" label="货品" :min-width="width('货品', 160)"><template #default="{row}"><el-button link type="primary" @click="inspectBinding(row)">{{ row.goodsCode }}</el-button></template></el-table-column>
      <el-table-column v-if="shown('名称')" prop="goodsName" label="名称" :min-width="width('名称', 160)"/>
      <el-table-column v-if="shown('具体位置')" label="具体位置" :min-width="width('具体位置', 300)"><template #default="{row}"><LocationDisplay :location="row"/></template></el-table-column>
      <el-table-column v-if="shown('用途')" label="用途" :width="width('用途', 120)"><template #default="s">{{ s.row.isPrimaryPick?'主拣货位':'其他存储位' }}</template></el-table-column>
      <el-table-column v-if="shown('状态')" label="状态" :width="width('状态', 100)"><template #default="s">{{ s.row.status==='ACTIVE'?'启用':'停用' }}</template></el-table-column>
      <el-table-column v-if="canManage && shown('操作')" :fixed="pin ? 'right' : false" label="操作" :width="width('操作', 100)"><template #default="s"><el-button v-if="s.row.status==='ACTIVE'" link type="warning" @click="unbind(s.row)">解绑</el-button></template></el-table-column>
    </WarehouseTable></el-tab-pane>
      <el-tab-pane label="库存分布" name="stock" v-if="canViewStock"><el-alert type="info" :closable="false" show-icon title="汇总 V2 库位余额与仓级待处理量；未建账的货品不会用 V1 SKU 库存填充。历史未知位置只显示“历史未定位”。"/><Replenishment :warehouse-id="warehouseId" :goods-id="goodsId" :manage="!!props.user?.permissions.includes('warehouse.goods.move')" @changed="loadStock"/><ExceptionDesk :goods-list="goods" :retire="!!props.user?.permissions.includes('warehouse.retire.manage')" :receive="!!props.user?.permissions.includes('warehouse.goods.receive')" style="margin-top:12px" :warehouse-id="warehouseId" :manage="!!props.user?.permissions.includes('warehouse.exceptions.process')" :outbound="!!props.user?.permissions.includes('warehouse.goods.outbound')" @changed="loadStock"/><h3>仓库货品汇总</h3><WarehouseTable name="summaries" :user-id="props.user?.id" :data="summaries" :loading="loading" empty="暂无仓库货品"
      identity="货品编码" :columns="['参考图', '货品编码', '名称', '建账状态', '可用', '锁定', '仓级待入', '仓级待出', '待上架', '异常', '历史未定位']"
      v-slot="{ shown, width, pin }">
      <el-table-column v-if="shown('参考图')" label="参考图" :width="width('参考图', 76)"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.warehouseGoodsId)" :label="row.goodsCode" /></template></el-table-column>
      <el-table-column v-if="shown('货品编码')" :fixed="pin ? 'left' : false" prop="goodsCode" label="货品编码" :min-width="width('货品编码', 150)"><template #default="{row}"><el-button link type="primary" @click="inspectSummary(row)">{{ row.goodsCode }}</el-button></template></el-table-column>
      <el-table-column v-if="shown('名称')" prop="goodsName" label="名称" :min-width="width('名称', 160)"/>
      <el-table-column v-if="shown('建账状态')" label="建账状态" :width="width('建账状态', 110)"><template #default="s"><el-tag :type="Number(s.row.balanceRows)?'success':'info'">{{ Number(s.row.balanceRows)?'已建账':'未建账' }}</el-tag></template></el-table-column>
      <el-table-column v-if="shown('可用')" label="可用" :width="width('可用', 105)"><template #default="s">{{ qty(s.row,'availableQty') }}</template></el-table-column>
      <el-table-column v-if="shown('锁定')" label="锁定" :width="width('锁定', 105)"><template #default="s">{{ qty(s.row,'lockedQty') }}</template></el-table-column>
      <el-table-column v-if="shown('仓级待入')" label="仓级待入" :width="width('仓级待入', 105)"><template #default="s">{{ locationId?'—':qty(s.row,'pendingInboundQty') }}</template></el-table-column>
      <el-table-column v-if="shown('仓级待出')" label="仓级待出" :width="width('仓级待出', 105)"><template #default="s">{{ locationId?'—':qty(s.row,'pendingOutboundQty') }}</template></el-table-column>
      <el-table-column v-if="shown('待上架')" label="待上架" :width="width('待上架', 105)"><template #default="s">{{ qty(s.row,'pendingPutawayQty') }}</template></el-table-column>
      <el-table-column v-if="shown('异常')" label="异常" :width="width('异常', 105)"><template #default="s">{{ qty(s.row,'abnormalQty') }}</template></el-table-column>
      <el-table-column v-if="shown('历史未定位')" label="历史未定位" :width="width('历史未定位', 130)"><template #default="s">{{ qty(s.row,'historicalUnlocatedQty') }}</template></el-table-column>
    </WarehouseTable><template v-if="goodsId && areas.length"><h3>分区合计</h3>
      <el-table :data="areas" size="small" stripe>
        <el-table-column prop="areaName" label="区域"/>
        <el-table-column prop="physicalQty" label="实物合计"/>
        <el-table-column prop="pickQty" label="可拣"/>
        <el-table-column prop="lockedQty" label="锁定"/>
        <el-table-column prop="pendingQty" label="待上架"/>
        <el-table-column prop="abnormalQty" label="异常"/>
      </el-table>
    </template><h3>库位余额明细</h3><WarehouseTable name="details" :user-id="props.user?.id" :data="details" :loading="loading" empty="尚无 V2 库位余额记录"
      identity="货品" :columns="['参考图', '货品', '库位 / 历史未定位', '区域', '可用', '锁定', '待上架', '异常', '更新时间']"
      v-slot="{ shown, width, pin }">
      <el-table-column v-if="shown('参考图')" label="参考图" :width="width('参考图', 76)"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(Number(row.warehouseGoodsId))" :label="String(row.goodsCode)" /></template></el-table-column>
      <el-table-column v-if="shown('货品')" :fixed="pin ? 'left' : false" prop="goodsCode" label="货品" :min-width="width('货品', 145)"><template #default="{row}"><el-button link type="primary" @click="inspectBalance(row)">{{ row.goodsCode }}</el-button></template></el-table-column>
      <el-table-column v-if="shown('库位 / 历史未定位')" label="库位 / 历史未定位" :min-width="width('库位 / 历史未定位', 300)"><template #default="{row}"><LocationDisplay :location="row"/></template></el-table-column>
      <el-table-column v-if="shown('可用')" label="可用" :width="width('可用', 105)"><template #default="s">{{ s.row.availableQty }}</template></el-table-column>
      <el-table-column v-if="shown('锁定')" prop="lockedQty" label="锁定" :width="width('锁定', 105)"/>
      <el-table-column v-if="shown('区域')" prop="areaName" label="区域" :width="width('区域',140)"/>
      <el-table-column v-if="shown('待上架')" label="待上架" :min-width="155">
        <template #default="{row}">{{ row.pendingPutawayQty }}
          <SplitPutaway v-if="warehouseId && row.binUse==='PENDING' && Number(row.pendingPutawayQty)>0 && props.user?.permissions.includes('warehouse.goods.putaway')" :key="warehouseId+'-'+row.id" :warehouse-id="warehouseId" :row="row" @changed="loadStock"/>
        </template>
      </el-table-column>
      <el-table-column v-if="shown('异常')" prop="abnormalQty" label="异常" :width="width('异常', 105)"/>
      <el-table-column v-if="shown('更新时间')" prop="updatedAt" label="更新时间" :min-width="width('更新时间', 180)"/>
    </WarehouseTable></el-tab-pane>
    </el-tabs>
    <el-dialog v-model="nodeDialog" title="新增区域 / 货架 / 层" width="500px"><el-form label-position="top"><el-form-item label="层级" required><el-select v-model="nodeForm.nodeKind" @change="resetNodeFields" style="width:100%"><el-option label="区域 / 排" value="AREA"/><el-option label="货架" value="SHELF"/><el-option label="层" value="LEVEL"/></el-select></el-form-item><el-form-item v-if="nodeForm.nodeKind!=='AREA'" :label="nodeForm.nodeKind==='SHELF'?'所属区域':'所属货架'" required><el-select v-model="nodeForm.parentId" filterable style="width:100%"><el-option v-for="n in parentNodes" :key="n.id" :label="nodePath(n)" :value="n.id"/></el-select></el-form-item><el-form-item label="编码" required><el-select v-if="nodeForm.nodeKind==='AREA'" v-model="nodeForm.nodeCode" @change="setZone"><el-option v-for="(name,code) in zones" :key="code" :label="code+' · '+name" :value="code"/></el-select><el-input v-else v-model="nodeForm.nodeCode" maxlength="40"/></el-form-item><el-form-item :label="nodeForm.nodeKind==='SHELF'?'货架名称（可选）':'名称'" :required="nodeForm.nodeKind!=='SHELF'"><el-input v-model="nodeForm.nodeName" maxlength="120"/></el-form-item></el-form><template #footer><el-button @click="nodeDialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="saveNode">保存</el-button></template></el-dialog>
    <el-dialog v-model="locationDialog" :title="editingLocationId?'编辑库位':'新增库位'" width="600px"><el-form label-position="top"><el-form-item label="所在层" required><el-select v-model="locationForm.levelId" style="width:100%" class="location-select" popper-class="location-select-dropdown" filterable><el-option v-for="n in nodes.filter(x=>x.nodeKind==='LEVEL')" :key="n.id" :label="nodePath(n)" :value="n.id"/></el-select></el-form-item><el-row :gutter="16"><el-col :span="12"><el-form-item label="库位编码（仓库内唯一）" required><el-input v-model="locationForm.locationCode" maxlength="80"/></el-form-item></el-col><el-col :span="12"><el-form-item label="位编码" required><el-input v-model="locationForm.slotCode" maxlength="40"/></el-form-item></el-col></el-row><el-form-item label="用途（按区域自动匹配）">{{ usage }}</el-form-item>
      <el-collapse><el-collapse-item title="高级设置 · 扫码编码与名称"><el-form-item label="扫码编码（仓库内唯一）"><el-input v-if="sameScan" :model-value="locationForm.locationCode.trim().toUpperCase()" readonly placeholder="随库位编码自动填写"/>
        <el-input v-else v-model="locationForm.scanCode" maxlength="100" placeholder="留空默认使用库位编码"/>
        <el-checkbox v-model="sameScan">与库位编码相同</el-checkbox></el-form-item><el-form-item label="名称"><el-input v-model="locationForm.locationName" maxlength="120"/></el-form-item></el-collapse-item></el-collapse><el-form-item label="具体位置预览">{{ locationPreview }}</el-form-item><el-form-item label="备注"><el-input v-model="locationForm.note" type="textarea" maxlength="1000"/></el-form-item></el-form><template #footer><el-button @click="locationDialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="saveLocation">保存</el-button></template></el-dialog>
    <el-dialog v-model="assignmentDialog" title="绑定货品与库位" width="500px"><el-form label-position="top"><el-form-item label="仓库货品" required><el-select v-model="assignmentForm.warehouseGoodsId" filterable style="width:100%"><el-option v-for="g in goods.filter(x=>x.status==='ACTIVE')" :key="g.id" :label="`${g.goodsCode} · ${g.goodsName}`" :value="g.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(g.id)" :label="g.goodsCode"/><span>{{ g.goodsCode }} · {{ g.goodsName }}<small>{{ g.specification||'无规格' }} · {{ g.unit }}</small></span></div></el-option></el-select></el-form-item><el-form-item label="启用库位" required><LocationSelect v-model="assignmentForm.locationId" :locations="allLocations.filter(x=>x.status==='ACTIVE' && x.binUse==='GOODS')" style="width:100%"/></el-form-item><p>同名日常位自动设为主位，备货箱自动设为备用位。</p></el-form><template #footer><el-button @click="assignmentDialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="saveAssignment">保存</el-button></template></el-dialog>
  </section>
</template>
<script setup lang="ts">
import {zones,zoneUsage} from '../utils/zones'
import Replenishment from '../components/Replenishment.vue'
import ExceptionDesk from '../components/ExceptionDesk.vue'
import SplitPutaway from '../components/SplitPutaway.vue'
import CapacityPlanner from '../components/CapacityPlanner.vue'
import ReserveShelf from '../components/ReserveShelf.vue'
import RackPlanner from '../components/RackPlanner.vue'
import WarehouseDetail from '../components/WarehouseDetail.vue'
const inspector=ref<InstanceType<typeof WarehouseDetail>>()
function inspectLocation(row:Location){
  inspector.value?.show('库位详情',{
    库位编码:row.locationCode,库位名称:row.locationName,完整位置:locationLabel(row),
    区域:row.areaCode,货架:row.shelfCode,层:row.levelCode,位:row.slotCode,
    扫码编码:row.scanCode,类型:locationTypeName(row.locationType),状态:row.status==='ACTIVE'?'启用':'停用',备注:row.note
  })
}
function inspectBinding(row:Assignment){
  inspector.value?.show('货品位点绑定',{
    货品编码:row.goodsCode,货品名称:row.goodsName,库位:locationLabel(row),
    用途:row.isPrimaryPick?'主拣货位':'其他存储位',状态:row.status==='ACTIVE'?'启用':'停用'
  })
}
function inspectSummary(row:Summary){
  inspector.value?.show('库存汇总',{
    货品编码:row.goodsCode,货品名称:row.goodsName,建账状态:Number(row.balanceRows)?'已建账':'未建账',
    可用:qty(row,'availableQty'),锁定:qty(row,'lockedQty'),仓级待入:qty(row,'pendingInboundQty'),
    仓级待出:qty(row,'pendingOutboundQty'),待上架:qty(row,'pendingPutawayQty'),
    异常:qty(row,'abnormalQty'),历史未定位:qty(row,'historicalUnlocatedQty')
  })
}
function inspectBalance(row:Record<string,unknown>){
  inspector.value?.show('库位余额',{
    货品编码:row.goodsCode,库位:locationLabel(row),可用:row.availableQty,锁定:row.lockedQty,
    待上架:row.pendingPutawayQty,异常:row.abnormalQty,更新时间:row.updatedAt
  })
}

import WarehouseTable from '../components/WarehouseTable.vue'
import LocationDisplay from '../components/LocationDisplay.vue'
import LocationSelect from '../components/LocationSelect.vue'
import { locationPath, locationLabel, locationTypeName } from '../utils/location'
import { computed,onMounted,reactive,ref,watch } from 'vue'
import { ElMessage,ElMessageBox } from 'element-plus'
import { useRoute } from 'vue-router'
import { api,type AuthUser } from '../api'
import ProductReferenceImage from '../components/ProductReferenceImage.vue'
import { useProductReferences } from '../utils/productReferences'
import { useWarehouseRefresh } from '../utils/warehouseUpdates'
type Warehouse={id:number;warehouseCode:string;warehouseName:string;status:string}
type Good={id:number;goodsCode:string;goodsName:string;specification?:string;unit:string;status:string}
type Node={id:number;parentId:number|null;nodeKind:string;nodeCode:string;nodeName:string}
type Location={binUse:string;locationPath?:string;locationTypeName?:string;id:number;warehouseId:number;levelId:number;locationCode:string;slotCode:string;locationName:string|null;scanCode:string|null;locationType:string;status:string;note:string|null;areaCode:string;shelfCode:string;levelCode:string}
type Assignment={locationId:number;locationPath?:string;id:number;warehouseGoodsId:number;goodsCode:string;goodsName:string;locationCode:string;status:string;isPrimaryPick:boolean}
type Summary={warehouseGoodsId:number;balanceRows:number;pendingBalanceId:number|null;availableQty:number;lockedQty:number;pendingPutawayQty:number;pendingInboundQty:number;pendingOutboundQty:number;abnormalQty:number;historicalUnlocatedQty:number;goodsCode:string;goodsName:string}
const props=defineProps<{user?:AuthUser;initialTab?:string}>()
const route=useRoute()
const canManage=computed(()=>props.user?.permissions.includes('button.locations.manage')??false),canViewLocations=computed(()=>props.user?.permissions.includes('warehouse.locations.view')??false),canViewStock=computed(()=>props.user?.permissions.includes('warehouse.location_stock.view')??false)
const tab=ref(props.initialTab||'locations'),warehouses=ref<Warehouse[]>([]),goods=ref<Good[]>([]),nodes=ref<Node[]>([]),locations=ref<Location[]>([]),allLocations=ref<Location[]>([]),assignments=ref<Assignment[]>([]),summaries=ref<Summary[]>([]),details=ref<Record<string,unknown>[]>([])
const goodsImages=useProductReferences('WAREHOUSE_GOODS')
const warehouseId=ref<number>(),goodsId=ref<number>(),locationId=ref<number>(),locationQuery=ref(''),loading=ref(false),saving=ref(false),nodeDialog=ref(false),locationDialog=ref(false),assignmentDialog=ref(false),editingLocationId=ref<number>()
const nodeForm=reactive({nodeKind:'AREA',parentId:undefined as number|undefined,nodeCode:'',nodeName:''}),locationForm=reactive({levelId:undefined as number|undefined,locationCode:'',slotCode:'',locationName:'',scanCode:'',note:''}),assignmentForm=reactive({warehouseGoodsId:undefined as number|undefined,locationId:undefined as number|undefined})

const onlyReview=ref(false)
const reviewCount=computed(()=>locations.value.filter(x=>x.binUse==='REVIEW').length)
const parentNodes=computed(()=>nodes.value.filter(n=>n.nodeKind===(nodeForm.nodeKind==='SHELF'?'AREA':'SHELF')))

const qty=(row:Summary,key:keyof Summary)=>(key==='pendingInboundQty'||key==='pendingOutboundQty'?row.pendingBalanceId:Number(row.balanceRows))?Number(row[key]).toFixed(4):'未建账'
const error=(e:unknown)=>ElMessage.error(e instanceof Error?e.message:'操作失败')
onMounted(async()=>{try{warehouses.value=(await api<{warehouses:Warehouse[]}>('/api/warehouse-locations/warehouses')).warehouses;warehouseId.value=warehouses.value.find(w=>w.status==='ACTIVE')?.id;goods.value=(await api<{goods:Good[]}>('/api/warehouse-locations/goods')).goods;void goodsImages.load(goods.value.map(g=>g.id));const selected=Number(route.query.goodsId);if(Number.isSafeInteger(selected)&&goods.value.some(g=>g.id===selected))goodsId.value=selected;await refresh()}catch(e){error(e)}})
watch(canViewStock,enabled=>{if(enabled&&warehouseId.value)loadStock()})
watch(canViewLocations,enabled=>{if(enabled&&warehouseId.value)refresh()})
useWarehouseRefresh(async()=>{
  if(!warehouseId.value||loading.value||saving.value)return
  if(tab.value==='assignments'&&canViewLocations.value){
    const wh=warehouseId.value,good=goodsId.value
    const result=await api<{assignments:Assignment[]}>(`/api/warehouse-locations/assignments?warehouseId=${wh}${good?`&goodsId=${good}`:''}`)
    if(wh===warehouseId.value&&good===goodsId.value)assignments.value=result.assignments
  }else if(tab.value==='stock'&&canViewStock.value)await loadStock()
})
async function refresh(){if(!warehouseId.value)return;loading.value=true;try{const wh=warehouseId.value;[nodes.value,locations.value,allLocations.value,assignments.value]=await Promise.all([api<{nodes:Node[]}>(`/api/warehouse-locations/nodes?warehouseId=${wh}`).then(x=>x.nodes),api<{locations:Location[]}>(`/api/warehouse-locations?warehouseId=${wh}${goodsId.value?`&goodsId=${goodsId.value}`:''}${locationQuery.value?`&q=${encodeURIComponent(locationQuery.value)}`:''}`).then(x=>x.locations),api<{locations:Location[]}>(`/api/warehouse-locations?warehouseId=${wh}`).then(x=>x.locations),canViewLocations.value?api<{assignments:Assignment[]}>(`/api/warehouse-locations/assignments?warehouseId=${wh}${goodsId.value?`&goodsId=${goodsId.value}`:''}`).then(x=>x.assignments):Promise.resolve([] as Assignment[])]);if(locationId.value&&!allLocations.value.some(x=>x.id===locationId.value))locationId.value=undefined;if(canViewStock.value)await loadStock()}catch(e){error(e)}finally{loading.value=false}}
async function loadLocations(){if(!warehouseId.value)return;try{locations.value=(await api<{locations:Location[]}>(`/api/warehouse-locations?warehouseId=${warehouseId.value}${goodsId.value?`&goodsId=${goodsId.value}`:''}${locationQuery.value?`&q=${encodeURIComponent(locationQuery.value)}`:''}`)).locations}catch(e){error(e)}}
const areas=ref<Record<string,unknown>[]>([])
let stockVersion=0
async function loadStock(){const version=++stockVersion;areas.value=[];if(!warehouseId.value||!canViewStock.value)return;const q=new URLSearchParams({warehouseId:String(warehouseId.value)});if(goodsId.value)q.set('goodsId',String(goodsId.value));if(locationId.value)q.set('locationId',String(locationId.value));try{const [s,d]=await Promise.all([api<{items:Summary[]}>(`/api/warehouse-locations/stock-summary?${q}`),api<{items:Record<string,unknown>[];areas:Record<string,unknown>[]}>(`/api/warehouse-locations/stock-details?${q}`)]);if(version!==stockVersion)return;areas.value=d.areas;summaries.value=s.items;details.value=d.items}catch(e){error(e)}}
function resetNodeFields(){Object.assign(nodeForm,{parentId:undefined,nodeCode:'',nodeName:''})}
function setZone(code:string){nodeForm.nodeName=zones[code]}
const usage=computed(()=>{
  const level=nodes.value.find(x=>x.id===locationForm.levelId)
  const shelf=nodes.value.find(x=>x.id===level?.parentId)
  const area=nodes.value.find(x=>x.id===shelf?.parentId)
  return area?zoneUsage(area.nodeCode):'选择所在层后自动匹配'
})
function openNode(){Object.assign(nodeForm,{nodeKind:'AREA',parentId:undefined,nodeCode:'',nodeName:''});nodeDialog.value=true}
const sameScan=ref(true)
function openLocation(row?:Location){sameScan.value=!row?.scanCode || row.scanCode===row.locationCode;editingLocationId.value=row?.id;Object.assign(locationForm,{levelId:row?.levelId,locationCode:row?.locationCode||'',slotCode:row?.slotCode||'',locationName:row?.locationName||'',scanCode:row?.scanCode||'',note:row?.note||''});locationDialog.value=true}
function nodePath(n:Node){const chain:string[]=[];let current:Node|undefined=n;const seen=new Set<number>();while(current&&!seen.has(current.id)){seen.add(current.id);chain.unshift(current.nodeName||current.nodeCode);current=nodes.value.find(x=>x.id===current?.parentId)}return [warehouses.value.find(w=>w.id===warehouseId.value)?.warehouseName,...chain].filter(Boolean).join(' / ')}
const locationPreview=computed(()=>{const level=nodes.value.find(n=>n.id===locationForm.levelId);return level?`${nodePath(level)} / ${locationForm.slotCode?locationForm.slotCode+'位':'请选择位编码'}`:'请选择所在层'})
async function saveNode(){if(!warehouseId.value||!nodeForm.nodeCode.trim()||(nodeForm.nodeKind!=='SHELF'&&!nodeForm.nodeName.trim())||(nodeForm.nodeKind!=='AREA'&&!nodeForm.parentId)){ElMessage.warning('请填写层级与父级');return}saving.value=true;try{await api('/api/warehouse-locations/nodes',{method:'POST',body:JSON.stringify({...nodeForm,warehouseId:warehouseId.value,parentId:nodeForm.nodeKind==='AREA'?null:nodeForm.parentId})});nodeDialog.value=false;await refresh();ElMessage.success('层级已创建')}catch(e){error(e)}finally{saving.value=false}}
async function saveLocation(){if(!warehouseId.value||!locationForm.levelId||!locationForm.locationCode.trim()||!locationForm.slotCode.trim()){ElMessage.warning('请填写层、库位编码和位编码');return}saving.value=true;try{await api(editingLocationId.value?`/api/warehouse-locations/${editingLocationId.value}`:'/api/warehouse-locations',{method:editingLocationId.value?'PUT':'POST',body:JSON.stringify({...locationForm,scanCode:sameScan.value?'':locationForm.scanCode,warehouseId:warehouseId.value})});locationDialog.value=false;await refresh();ElMessage.success('库位已保存')}catch(e){error(e)}finally{saving.value=false}}
async function changeStatus(row:Location,activate:boolean){try{if(!activate)await ElMessageBox.confirm(`停用库位 ${locationLabel(row)}？有库存、任务或货品绑定时会拒绝。`,'停用库位',{type:'warning'});await api(`/api/warehouse-locations/${row.id}/${activate?'activate':'deactivate'}`,{method:'POST'});await refresh();ElMessage.success(activate?'库位已启用':'库位已停用')}catch(e){if(e!=='cancel'&&e!=='close')error(e)}}
async function saveAssignment(){if(!warehouseId.value||!assignmentForm.warehouseGoodsId||!assignmentForm.locationId){ElMessage.warning('请选择货品和库位');return}saving.value=true;try{await api('/api/warehouse-locations/assignments',{method:'POST',body:JSON.stringify({...assignmentForm,warehouseId:warehouseId.value})});assignmentDialog.value=false;await refresh();ElMessage.success('货品库位已绑定')}catch(e){error(e)}finally{saving.value=false}}
async function unbind(row:Assignment){try{await ElMessageBox.confirm(`解绑 ${row.goodsCode} 与 ${locationLabel(row)}？`,'解绑货品库位',{type:'warning'});await api(`/api/warehouse-locations/assignments/${row.id}/deactivate`,{method:'POST'});await refresh();ElMessage.success('绑定已停用')}catch(e){if(e!=='cancel'&&e!=='close')error(e)}}
</script>
<style scoped>
.goods-option{display:flex;align-items:center;gap:10px}.goods-option small{display:block;color:#909399}
</style>
