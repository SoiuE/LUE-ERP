<template>
  <div class="page-stack">
    <div v-if="mobileCreate" class="mobile-page-title">
      <h1>新建货品采购单</h1>
      <p v-if="createdNo">已创建 {{createdNo}}，可在电脑端按单号查看。</p>
      <van-button block type="primary" @click="createVisible=true">{{createdNo?'继续新建':'填写采购单'}}</van-button>
    </div>
    <template v-else>
    <div class="page-heading"><div><div class="eyebrow">GOODS PROCUREMENT</div><h1>货品采购与库存作业</h1><p>采购确认、分批实收、待上架、上架与同仓移库</p></div><el-tooltip :content="canPurchase?'新建货品采购单':'当前账号没有货品采购写权限'"><span><el-button type="primary" :disabled="!canPurchase" @click="createVisible=true">新建货品采购单</el-button></span></el-tooltip></div>
    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="changeTab">
        <el-tab-pane label="采购单" name="purchases"/><el-tab-pane label="按库位库存" name="stock"/><el-tab-pane label="库存流水" name="flows"/>
      </el-tabs>
      <el-tag v-if="task" closable @close="task=undefined" style="margin:8px 0">待办筛选 · {{ task.label }}（{{ filteredRows.length }}）</el-tag>
      <div v-if="tab!=='purchases'" class="toolbar"><el-select v-model="filterWarehouse" clearable placeholder="全部仓库" style="width:180px" @change="load"><el-option v-for="x in lookups.warehouses" :key="x.id" :label="x.warehouseName" :value="x.id"/></el-select><el-select v-model="filterGoods" clearable filterable placeholder="全部货品" style="width:260px" @change="load"><el-option v-for="x in lookups.goods" :key="x.id" :label="`${x.goodsCode} · ${x.goodsName}`" :value="x.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(x.id)" :label="x.goodsCode"/><span>{{ x.goodsCode }} · {{ x.goodsName }}<small>{{ x.specification||'无规格' }} · {{ x.unit||'—' }}</small></span></div></el-option></el-select><el-button @click="load">刷新</el-button><el-button v-if="canPutaway" type="primary" @click="openAction('putaway')">上架</el-button><el-button v-if="canMove" type="primary" @click="openAction('move')">同仓移库</el-button></div>
      <el-table v-if="tab==='purchases'" :data="filteredRows" v-loading="loading" stripe><el-table-column prop="poNo" label="采购单号" min-width="170"/><el-table-column prop="supplierName" label="供应商" min-width="140"/><el-table-column prop="warehouseName" label="采购仓库" min-width="140"><template #default="{row}">{{ row.warehouseName||'—' }}</template></el-table-column><el-table-column prop="trackingNo" label="快递单号" min-width="150"><template #default="{row}">{{ row.trackingNo||'—' }}</template></el-table-column><el-table-column prop="orderNo" label="供应商订单号" min-width="150"><template #default="{row}">{{ row.orderNo||'—' }}</template></el-table-column><el-table-column prop="status" label="采购状态" min-width="120"><template #default="{row}">{{ statusText(row.status) }}</template></el-table-column><el-table-column prop="expectedArrivalDate" label="预计到货日期" min-width="130"><template #default="{row}">{{ row.expectedArrivalDate||'—' }}</template></el-table-column><el-table-column prop="createdAt" label="创建时间" min-width="170"><template #default="{row}">{{ formatChinaDateTime(row.createdAt) }}</template></el-table-column><el-table-column label="操作" width="260" fixed="right"><template #default="{row}"><el-button link @click="openDetail(row.id)">查看明细</el-button><el-button v-if="canPurchase&&row.status==='DRAFT'" link type="primary" @click="openConfirm(row.id)">确认采购</el-button><el-button v-if="canReceive&&['CONFIRMED','PARTIALLY_RECEIVED'].includes(row.status)" link type="success" @click="openReceipt(row.id)">分批收货</el-button></template></el-table-column></el-table>
      <el-table v-else-if="tab==='stock'" :data="filteredRows" v-loading="loading" stripe><el-table-column prop="warehouseCode" label="仓库"/><el-table-column label="参考图" width="76"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.goodsId)" :label="row.goodsCode" /></template></el-table-column><el-table-column prop="goodsCode" label="货品"/><el-table-column prop="goodsName" label="名称"/><el-table-column label="具体位置" min-width="300"><template #default="{row}"><LocationDisplay :location="row"/></template></el-table-column><el-table-column prop="locationTypeName" label="类型"/><el-table-column prop="availableQty" label="可拣数量"/><el-table-column prop="pendingPutawayQty" label="待上架"/><el-table-column prop="averageUnitCost" label="均价（人民币）"/></el-table>
      <el-table v-else :data="filteredRows" v-loading="loading" stripe><el-table-column prop="createdAt" label="时间"><template #default="{row}">{{ formatChinaDateTime(row.createdAt) }}</template></el-table-column><el-table-column prop="documentId" label="单据 ID"/><el-table-column prop="flowType" label="类型"/><el-table-column label="参考图" width="76"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.goodsId)" :label="row.goodsCode" /></template></el-table-column><el-table-column prop="goodsCode" label="货品"/><el-table-column label="具体位置" min-width="300"><template #default="{row}"><LocationDisplay :location="row"/></template></el-table-column><el-table-column prop="abnormalDelta" label="异常变化"/><el-table-column prop="availableDelta" label="可拣变化"/><el-table-column prop="pendingPutawayDelta" label="待上架变化"/><el-table-column prop="unitCostSnapshot" label="成本快照"/><el-table-column prop="operatorId" label="操作人 ID"/></el-table>
    </el-card>
    </template>
    <el-dialog :fullscreen="mobileCreate" :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving" v-model="createVisible" title="新建货品采购单" width="min(1150px,96vw)"><el-form label-position="top"><el-form-item label="供应商"><el-select v-model="createForm.supplierId" filterable clearable :disabled="supplierLocked||saving" placeholder="手动选择，或由已绑定来源带入"><el-option v-for="x in lookups.suppliers" :key="x.id" :label="x.supplierName" :value="x.id"/></el-select></el-form-item><el-form-item label="采购目标仓库"><el-select v-model="createForm.warehouseId"><el-option v-for="x in lookups.warehouses" :key="x.id" :label="x.warehouseName" :value="x.id"/></el-select></el-form-item><el-form-item label="预计到货"><el-date-picker v-model="createForm.expectedArrivalDate" type="date" value-format="YYYY-MM-DD"/></el-form-item><el-form-item label="快递单号"><el-input v-model="createForm.trackingNo"/></el-form-item><el-form-item label="供应商订单号"><el-input v-model="createForm.orderNo"/></el-form-item></el-form>
      <div class="cost-fields">
        <label>整单运费（元）<el-input-number v-model="createForm.freight" :min="0" :precision="4" :controls="false"/></label>
        <label>其他入库费用（元）<el-input-number v-model="createForm.extra" :min="0" :precision="4" :controls="false"/></label>
        <label>分摊方式<el-select v-model="createForm.basis" style="width:145px">
          <el-option v-for="(label,value) in feeLabels" :key="value" :value="value" :label="label"/>
        </el-select></label>
        <strong>预计到仓总额 ¥{{estimatedTotal}}</strong>
      </div>
      <p v-if="hasFees">下单单价不含上述费用。确认时按确认量重新分摊，首次入账后锁定确认量。费用创建后不可修改。</p>
      <p v-if="supplierLocked">供应商随已绑定来源锁定。如需更换，请先清除对应来源或另建采购单。</p>
      <div v-if="mobileCreate">
        <section v-for="(row,$index) in createForm.items" :key="$index" class="phone-line">
          <strong>货品 {{$index+1}}</strong>
          <el-select v-model="row.goodsId" filterable @change="suggest(row)"><el-option v-for="x in lookups.goods" :key="x.id" :label="`${x.goodsCode} · ${x.goodsName}`" :value="x.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(x.id)" :label="x.goodsCode"/><span>{{ x.goodsCode }} · {{ x.goodsName }}<small>{{ x.specification||'无规格' }} · {{ x.unit||'—' }}</small></span></div></el-option></el-select>
          <div v-if="canSource"><el-button link type="primary" :disabled="!row.goodsId||saving" @click="openSources(row)">{{row.sourceId?xp(row.sourceId)+' · 更换':'选来源 / 查历史价'}}</el-button>
          <template v-if="row.sourceId">
            <el-button link :disabled="saving" @click="suggest(row)">清除</el-button>
            <div>{{row.sourceSpec}} · ¥{{row.sourceQuote}} / {{row.sourceUnit}}</div>
            <small v-if="Number(row.suggestedPrice)!==Number(row.sourceQuote)">下单价已调整，保留原报价</small>
          </template></div>
          <label>数量 <el-input-number v-model="row.quantity" :min="0.0001" :precision="4"/></label>
          <label>下单单价（元） <el-input-number v-model="row.suggestedPrice" :min="0" :precision="4"/></label>
          <label v-if="hasFees&&createForm.basis==='WEIGHT'">单份重量（g） <el-input-number v-model="row.weightG" :min="0.001" :max="1000000" :precision="3"/></label>
          <span v-if="hasFees">预计分摊 ¥{{estimatedShares[$index]??'待补齐'}}</span>
          <el-button link type="danger" @click="createForm.items.splice($index,1)">删除本行</el-button>
        </section>
      </div>
      <el-table v-else :data="createForm.items"><el-table-column label="仓库货品" min-width="280"><template #default="{row}"><el-select v-model="row.goodsId" filterable @change="suggest(row)"><el-option v-for="x in lookups.goods" :key="x.id" :label="`${x.goodsCode} · ${x.goodsName}`" :value="x.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(x.id)" :label="x.goodsCode"/><span>{{ x.goodsCode }} · {{ x.goodsName }}<small>{{ x.specification||'无规格' }} · {{ x.unit||'—' }}</small></span></div></el-option></el-select></template></el-table-column>
      <el-table-column v-if="canSource" label="采购来源 / 原报价" min-width="230">
        <template #default="{row}">
          <el-button link type="primary" :disabled="!row.goodsId||saving" @click="openSources(row)">{{row.sourceId?xp(row.sourceId)+' · 更换':'选来源 / 查历史价'}}</el-button>
          <template v-if="row.sourceId">
            <el-button link :disabled="saving" @click="suggest(row)">清除</el-button>
            <div>{{row.sourceSpec}} · ¥{{row.sourceQuote}} / {{row.sourceUnit}}</div>
            <small v-if="Number(row.suggestedPrice)!==Number(row.sourceQuote)">下单价已调整，保留原报价</small>
          </template>
        </template>
      </el-table-column>
      <el-table-column v-if="hasFees && createForm.basis==='WEIGHT'" label="单份重量（g）" width="145"><template #default="{row}">
        <el-input-number style="width:125px" v-model="row.weightG" :min="0.001" :max="1000000" :precision="3" :controls="false" placeholder="必填"/>
      </template></el-table-column>
      <el-table-column v-if="hasFees" label="预计分摊（元）" width="129"><template #default="{$index}">{{estimatedShares[$index]??'待补齐'}}</template></el-table-column>
      <el-table-column label="数量" width="170"><template #default="{row}"><el-input-number v-model="row.quantity" :min="0.0001" :precision="4"/></template></el-table-column><el-table-column label="下单单价（元）" width="175"><template #default="{row}"><el-input-number v-model="row.suggestedPrice" :min="0" :precision="4"/></template></el-table-column><el-table-column label="" width="62"><template #default="{$index}"><el-button link type="danger" @click="createForm.items.splice($index,1)">删除</el-button></template></el-table-column></el-table><el-button @click="createForm.items.push({goodsId:null,quantity:1,suggestedPrice:0})">添加货品</el-button><template #footer><el-button @click="createVisible=false">取消</el-button><el-button type="primary" :loading="saving" @click="createPurchase">创建</el-button></template></el-dialog>
    <el-dialog v-model="sourceVisible" :title="'采购来源与实收价 · '+sourceGoods?.goodsCode+' · '+sourceGoods?.goodsName" width="min(1000px,96vw)" append-to-body>
      <div v-loading="sourceBusy">
        <el-alert :closable="false" type="info" title="已绑定来源可带入供应商和报价。未绑定来源需手动核对。不同供应商请分单，比较价格前请核对包装。"/>
        <el-table :data="sourceRows" max-height="305" empty-text="没有匹配的已审核来源，仍可手工下单">
          <el-table-column label="来源 / 标题" min-width="200"><template #default="{row}">
            <a :href="row.url" target="_blank" rel="noopener noreferrer">{{xp(row.id)}} ↗</a>
            <div>{{row.title}}</div>
          </template></el-table-column>
          <el-table-column label="绑定供应商" min-width="145"><template #default="{row}">
            <div>{{row.supplierName||'未绑定'}}<el-tag v-if="!Number(row.supplierEnabled)" type="danger">已停用</el-tag></div>
            <el-button v-if="canBind" link type="primary" @click="editBinding(row)">{{row.supplierId?'维护绑定':'绑定供应商'}}</el-button>
          </template></el-table-column>
          <el-table-column label="采购规格" min-width="145"><template #default="{row}">
            {{row.specification}}<div v-if="row.pieces">每{{row.unit}} {{row.pieces}}{{row.pieceUnit}}</div>
            <small v-if="!row.recordedUnit">旧来源，单位待核实</small>
          </template></el-table-column>
          <el-table-column label="报价（元）" width="139"><template #default="{row}">{{row.quote}} / {{row.unit}}</template></el-table-column>
          <el-table-column label="每百内含单位（元）" width="177"><template #default="{row}">{{row.perHundred!=null?row.perHundred+' / 100'+row.pieceUnit:'—'}}</template></el-table-column>
          <el-table-column width="95"><template #default="{row}"><el-button type="primary" link :disabled="!Number(row.supplierEnabled)" @click="useSource(row)">选用报价</el-button></template></el-table-column>
        </el-table>
        <h4>最近 10 笔实收 · 同货品全部供应商</h4>
        <el-table :data="historyRows" max-height="245" empty-text="暂无实收记录">
          <el-table-column label="收货时间" width="170"><template #default="{row}">{{formatChinaDateTime(row.receivedAt)}}</template></el-table-column>
          <el-table-column prop="poNo" label="采购单" min-width="165"/>
          <el-table-column prop="supplierName" label="供应商" min-width="130"/>
          <el-table-column label="来源" width="130"><template #default="{row}">{{row.sourceId?xp(row.sourceId):'—'}}</template></el-table-column>
          <el-table-column prop="quantity" label="实收量"/>
          <el-table-column label="实收单价（元）" min-width="140"><template #default="{row}">{{row.price}}{{row.unit?' / '+row.unit:''}}</template></el-table-column>
        </el-table>
      </div>
    </el-dialog>
    <el-dialog v-model="bindingVisible" title="维护采购来源供应商" width="min(480px,94vw)" append-to-body :close-on-click-modal="false" :show-close="!bindingSaving" :close-on-press-escape="!bindingSaving">
      <template v-if="bindingSource">
        <a :href="bindingSource.url" target="_blank" rel="noopener noreferrer">{{xp(bindingSource.id)}} · {{bindingSource.title}} ↗</a>
        <p>当前供应商　{{bindingSource.supplierName||'未绑定'}}</p>
        <el-select v-model="bindingSupplier" filterable clearable placeholder="选择启用的供应商" :disabled="bindingSaving">
          <el-option v-for="s in lookups.suppliers" :key="s.id" :label="s.supplierName" :value="s.id"/>
        </el-select>
        <p>保存立即生效，关闭采购单不会撤销。历史订单不变，已选择该来源的明细需要重新选用报价。</p>
      </template>
      <template #footer>
        <el-button v-if="bindingSource?.supplierId" type="danger" link :disabled="bindingSaving" @click="saveBinding(null)">解除绑定</el-button>
        <el-button :disabled="bindingSaving" @click="bindingVisible=false">取消</el-button>
        <el-button type="primary" :loading="bindingSaving" :disabled="!bindingSupplier||bindingSupplier===bindingSource?.supplierId" @click="saveBinding(bindingSupplier)">确认保存</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="detailVisible" :title="`采购单明细 · ${detail?.poNo||''}`" width="min(1400px,96vw)"><el-descriptions v-if="detail" :column="2" border class="purchase-meta"><el-descriptions-item v-if="detail.charges" label="整单费用" :span="2">
        运费 ¥{{detail.charges.freight}}　其他 ¥{{detail.charges.extra}}　{{feeLabels[detail.charges.basis]}}
      </el-descriptions-item><el-descriptions-item label="采购单号">{{ detail.poNo }}</el-descriptions-item><el-descriptions-item label="采购状态">{{ statusText(detail.status) }}</el-descriptions-item><el-descriptions-item label="供应商">{{ detail.supplierName||'—' }}</el-descriptions-item><el-descriptions-item label="采购仓库">{{ detail.warehouseName||'—' }}</el-descriptions-item><el-descriptions-item label="快递单号">{{ detail.trackingNo||'—' }}</el-descriptions-item><el-descriptions-item label="供应商订单号">{{ detail.orderNo||'—' }}</el-descriptions-item><el-descriptions-item label="预计到货日期">{{ detail.expectedArrivalDate||'—' }}</el-descriptions-item><el-descriptions-item label="创建时间">{{ formatChinaDateTime(detail.createdAt) }}</el-descriptions-item><el-descriptions-item label="备注" :span="2">{{ detail.note||'—' }}</el-descriptions-item></el-descriptions><el-table :data="detail?.items||[]" style="margin-top:16px"><el-table-column label="参考图" width="76"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.goodsId)" :label="row.goodsCode" /></template></el-table-column><el-table-column prop="goodsCode" label="货品编码" min-width="130"/><el-table-column prop="goodsName" label="货品名称" min-width="160"/><el-table-column prop="unit" label="单位" width="90"/><el-table-column prop="orderedQty" label="采购数量" width="100"/><el-table-column prop="confirmedQty" label="确认数量" width="100"/><el-table-column prop="receivedQty" label="已收数量" width="100"/><el-table-column v-if="canSource" label="下单时的采购来源" min-width="215">
        <template #default="{row}">
          <template v-if="row.source">
            <a :href="row.source.url" target="_blank" rel="noopener noreferrer">{{xp(row.source.sourceId)}} ↗</a>
            <div>{{row.source.specification}} · ¥{{row.source.quote}} / {{row.source.unit}}</div>
            <small v-if="row.source.pieces">每{{row.source.unit}} {{row.source.pieces}}{{row.source.pieceUnit}}</small>
          </template>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column prop="suggestedPrice" label="下单单价（元）" width="120"/><el-table-column prop="totalAmount" label="下单货款（元）" width="130"/>
      <el-table-column v-if="detail?.charges" label="分摊 / 已入账（元）" width="175"><template #default="{row}">
        {{row.charge?.allocated}} / {{row.charge?.applied}}
        <div v-if="row.charge?.weightG">{{row.charge.weightG}} g / {{row.unit}}</div>
      </template></el-table-column>
      <el-table-column v-if="detail?.charges" label="已收到仓成本（元）" width="170"><template #default="{row}">
        {{row.charge?.landed}}
        <div v-if="row.receivedQty>0">均价 {{(row.charge.landed/row.receivedQty).toFixed(6)}}</div>
      </template></el-table-column></el-table><template #footer><el-button @click="detailVisible=false">关闭</el-button></template></el-dialog>
    <el-dialog v-model="confirmVisible" title="确认采购货品" width="min(940px,96vw)">
      <p v-if="detail?.charges">{{feeLabels[detail.charges.basis]}} · 整单费用 ¥{{(Number(detail.charges.freight)+Number(detail.charges.extra)).toFixed(4)}}。首次入账后不能更改确认量。</p><el-table :data="detail?.items||[]"><el-table-column label="参考图" width="76"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.goodsId)" :label="row.goodsCode" /></template></el-table-column><el-table-column prop="goodsCode" label="货品"/><el-table-column prop="orderedQty" label="订购"/><el-table-column v-if="detail?.charges" label="预计费用"><template #default="{$index}">{{confirmedShares[$index]??'—'}}</template></el-table-column><el-table-column label="确认数量"><template #default="{row}"><el-input-number :disabled="!!detail?.charges && detail.status==='PARTIALLY_RECEIVED'" v-model="row.confirmInput" :min="0" :precision="4"/></template></el-table-column><el-table-column label="超量原因"><template #default="{row}"><el-input v-model="row.reason"/></template></el-table-column></el-table><template #footer><el-button @click="confirmVisible=false">取消</el-button><el-button type="primary" :loading="saving" @click="confirmPurchase">确认</el-button></template></el-dialog>
    <el-dialog v-model="receiptVisible" :title="`分批收货 · ${detail?.poNo||''}`" width="min(960px, 96vw)">
      <el-descriptions :column="2" border><el-descriptions-item label="供应商">{{ detail?.supplierName }}</el-descriptions-item><el-descriptions-item label="所属仓库">{{ detail?.warehouseName }}</el-descriptions-item><el-descriptions-item label="快递单号">{{ detail?.trackingNo||'—' }}</el-descriptions-item><el-descriptions-item label="供应商订单号">{{ detail?.orderNo||'—' }}</el-descriptions-item></el-descriptions>
      <div class="receipt-toolbar"><span>勾选货品，展开填写数量、单价和库位。</span><div><el-button size="small" @click="selectAllReceivable">全选待收明细</el-button><el-button size="small" @click="receiptTable?.clearSelection()">取消全选</el-button></div></div>
      <el-alert title="满位自动隐藏。可选同款备货箱或号段匹配的 BH 空箱，收货时自动开箱绑定。单箱放不下请调小实到总数，分批收货。" type="info" :closable="false" show-icon/>
      <el-alert v-if="!receiptLocations.length" title="没有可用收货库位，请先建立待上架位或未绑定货品的正式库位。" type="warning" :closable="false" show-icon/>
      <el-alert v-if="detail?.charges" type="warning" :closable="false" title="实收单价只填写货款。运费与附加费用按实收进度自动入账，请勿重复计入。"/>
      <el-table ref="receiptTable" :data="detail?.items||[]" row-key="id" :expand-row-keys="receiptExpandedRows" @selection-change="receiptSelected=$event" style="margin-top:12px">
        <el-table-column type="selection" width="48" :selectable="canSelectReceiptLine"/>
        <el-table-column type="expand" width="48"><template #default="{row}"><div class="receipt-line-fields" v-if="canSelectReceiptLine(row)"><label>实到总数（含错发）<el-input-number v-model="row.receiveQty" :min="0.0001" :precision="4" controls-position="right"/></label><div v-if="row.charge" class="receipt-note">本行分摊 ¥{{row.charge.allocated}} · 已入账 ¥{{row.charge.applied}} · 本次预计分摊 ¥{{batchFee(row)}}</div><label>实际单价（元）<el-input-number v-model="row.actualUnitPrice" :min="0" :precision="4" controls-position="right"/></label><label class="receipt-note" v-if="normalQty(row)>0">良品库位<LocationSelect v-model="row.locationId" :locations="availableReceiptLocations(row)" placeholder="请选择库位" style="width:100%" receipt/><small v-if="!availableReceiptLocations(row).length">无可用库位，请检查 BH 货架号段、空箱容量或待上架位。</small></label><template v-if="canQuality">
          <label v-if="batches(row).length">关联错发补货（可选）
            <el-select v-model="row.wrongDeliveryId" clearable placeholder="普通收货" @change="setBatch(row)">
              <el-option v-for="b in batches(row)" :key="b.id" :value="b.id" :label="b.batch+' · 余 '+Number(b.outstanding)+' · '+b.tracking"/>
            </el-select>
          </label>
          <label v-if="row.wrongDeliveryId">补发物流单号<el-input v-model.trim="row.replacementTracking" maxlength="100"/></label>
          <label>其中残次（计入采购）<el-input-number v-model="row.defects" :min="0" :precision="4" controls-position="right" @change="recommend(row,'CC')"/></label>
          <label>其中错发（不计采购）<el-input-number v-model="row.wrong" :min="0" :precision="4" controls-position="right" @change="recommend(row,'TG')"/></label>
          <label v-if="row.defects>0">残次隔离箱
            <el-select v-model="row.ccId" filterable placeholder="选择 CC 箱">
              <el-option v-for="b in suitable(row,'CC')" :key="b.id" :value="b.id" :label="b.code+' · 余 '+Number(b.room)"/>
            </el-select>
          </label>
          <label v-if="row.wrong>0">错发暂存箱（独占）
            <el-select v-model="row.tgId" filterable placeholder="选择 TG 空箱">
              <el-option v-for="b in suitable(row,'TG')" :key="b.id" :value="b.id" :label="b.code+' · 余 '+Number(b.room)"/>
            </el-select>
          </label>
          <label v-if="row.defects||row.wrong" class="receipt-note">异常原因及错发实物描述
            <el-input v-model.trim="row.qualityReason" maxlength="500" placeholder="如 8 件破损，另有 2 件错发蓝款"/>
            <small>良品 {{normalQty(row)}} 件 · 采购计收 {{accepted(row)}} 件 · 错发品待退供，原货仍待收。仅推荐容量足够的库位。</small>
          </label>
        </template><label>超量原因<el-input v-model="row.overReceiptReason" placeholder="超出确认量时填写"/></label><label class="receipt-note">收货备注<el-input v-model="row.receiptNote" maxlength="1000" show-word-limit placeholder="选填，随收货记录保存"/></label></div><div v-else class="receipt-complete">该明细已全部收货</div></template></el-table-column>
        <el-table-column label="参考图" width="76"><template #default="{row}"><ProductReferenceImage :reference="goodsImages.get(row.goodsId)" :label="row.goodsCode" /></template></el-table-column><el-table-column prop="goodsCode" label="货品编码" min-width="120"/><el-table-column prop="goodsName" label="货品名称" min-width="150"/><el-table-column prop="unit" label="单位" width="65"/><el-table-column prop="orderedQty" label="采购数量" width="90"/><el-table-column prop="confirmedQty" label="确认数量" width="90"/><el-table-column prop="receivedQty" label="已收数量" width="90"/><el-table-column label="待收数量" width="90"><template #default="{row}">{{ remainingReceiptQuantity(row) }}</template></el-table-column>
      </el-table>
      <template #footer><div class="receipt-footer"><span>已选 {{ receiptSelected.length }} 项 · 本次货款 ¥{{ selectedReceiptTotal.toFixed(4) }}</span><div><el-button :disabled="saving" @click="receiptVisible=false">取消</el-button><el-button :disabled="!canReceive||!receivableItems.length||saving" @click="receiveAll">一键全部按采购单收货</el-button><el-button type="primary" :disabled="!canReceive||!receiptSelected.length" :loading="saving" @click="receive(false)">确认收货已选货品</el-button></div></div></template>
    </el-dialog>
    <el-dialog v-model="actionVisible" :title="actionType==='putaway'?'上架确认':'同仓移库确认'" width="650px"><el-form label-position="top"><el-form-item label="仓库"><el-select v-model="action.warehouseId" @change="loadLocations('action')"><el-option v-for="x in lookups.warehouses" :key="x.id" :label="x.warehouseName" :value="x.id"/></el-select></el-form-item><el-form-item label="货品"><el-select v-model="action.goodsId" filterable @change="loadPutawayLocations"><el-option v-for="x in lookups.goods" :key="x.id" :label="`${x.goodsCode} · ${x.goodsName}`" :value="x.id" style="height:64px"><div class="goods-option"><ProductReferenceImage :reference="goodsImages.get(x.id)" :label="x.goodsCode"/><span>{{ x.goodsCode }} · {{ x.goodsName }}<small>{{ x.specification||'无规格' }} · {{ x.unit||'—' }}</small></span></div></el-option></el-select></el-form-item><el-form-item label="来源位"><LocationSelect v-model="action.sourceLocationId" :locations="actionLocations.filter((v:any)=>actionType==='putaway'?v.locationType==='PENDING_PUTAWAY':!['PENDING_PUTAWAY','QUARANTINE'].includes(v.locationType))" /></el-form-item><el-form-item label="目标正式库位"><LocationSelect v-model="action.targetLocationId" :locations="actionType==='putaway'?putawayLocations:actionLocations.filter((v:any)=>!['PENDING_PUTAWAY','QUARANTINE'].includes(v.locationType))" :goods-id="actionType==='putaway'?action.goodsId:undefined" placeholder="先选择仓库和货品" /></el-form-item><el-form-item label="数量"><el-input-number v-model="action.quantity" :min="0.0001" :precision="4"/></el-form-item></el-form><template #footer><el-button @click="actionVisible=false">取消</el-button><el-button type="primary" :loading="saving" @click="submitAction">确认</el-button></template></el-dialog>
  </div>
</template>
<script setup lang="ts">
import { useRoute } from 'vue-router'
import { matchesTask,tasks } from '../utils/workspace'
import LocationDisplay from '../components/LocationDisplay.vue'
import LocationSelect from '../components/LocationSelect.vue'
import { locationLabel } from '../utils/location'
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, type AuthUser } from '../api'
import ProductReferenceImage from '../components/ProductReferenceImage.vue'
import { useProductReferences } from '../utils/productReferences'
import { formatChinaDateTime } from '../utils/chinaTime'
import { useWarehouseRefresh } from '../utils/warehouseUpdates'

const root='/api/goods-procurement'
const statusText=(value?:string)=>({DRAFT:'待确认',CONFIRMED:'已确认待收货',PARTIALLY_RECEIVED:'部分收货',RECEIVED:'已全部收货',CLOSED:'已关闭'} as Record<string,string>)[value||'']||value||'—'
const props=defineProps<{user?:AuthUser;mobileCreate?:boolean}>()
const canPurchase=computed(()=>props.user?.permissions.includes('warehouse.goods.purchase')===true)
const canQuality=computed(()=>props.user?.permissions.includes('warehouse.exceptions.process')===true)
const qualityBins=ref<any[]>([]),returnedBatches=ref<any[]>([])
function batches(row:any){return returnedBatches.value.filter(b=>b.itemId===row.id)}
function setBatch(row:any){
  const selected=batches(row).find(b=>b.id===row.wrongDeliveryId)
  row.replacementTracking=''
  if(selected)row.receiveQty=Math.min(Number(selected.outstanding),remainingReceiptQuantity(row))
}
const accepted=(r:any)=>Number((Number(r.receiveQty||0)-Number(r.wrong||0)).toFixed(4))
const normalQty=(r:any)=>Number((accepted(r)-Number(r.defects||0)).toFixed(4))
function suitable(row:any,zone:string){
  const field=zone==='CC'?'ccId':'tgId'
  return qualityBins.value.filter(b=>b.zone===zone&&Number(b.room)>=Number(zone==='CC'?row.defects:row.wrong)
    &&(!b.occupied||(zone==='CC'&&b.occupied===row.goodsId))
    &&!receiptSelected.value.some(r=>r!==row&&r[field]===b.id))
    .sort((a,b)=>Number(!!b.occupied)-Number(!!a.occupied))
}
function recommend(row:any,zone:string){
  const bad=zone==='CC'
  row[bad?'ccId':'tgId']=(bad?row.defects:row.wrong)>0?suitable(row,zone)[0]?.id:null
}
const canReceive=computed(()=>props.user?.permissions.includes('warehouse.goods.receive')===true)
const canPutaway=computed(()=>props.user?.permissions.includes('warehouse.goods.putaway')===true)
const canMove=computed(()=>props.user?.permissions.includes('warehouse.goods.move')===true)
const initialTask=useRoute().query.task
const task=ref(tasks.find(t=>t.key===initialTask && t.source!=='documents'))
const tab=ref(task.value?.source??'purchases'),rows=ref<any[]>([]),loading=ref(false),saving=ref(false)
const lookups=reactive<any>({suppliers:[],goods:[],warehouses:[]})
const goodsImages=useProductReferences('WAREHOUSE_GOODS')
const filterWarehouse=ref<number>(),filterGoods=ref<number>()
const receivableItems=computed(()=>detail.value?.items?.filter((x:any)=>Number(x.confirmedQty)>Number(x.receivedQty))||[])
const createdNo=ref('')
const createVisible=ref(!!props.mobileCreate),detailVisible=ref(false),confirmVisible=ref(false),receiptVisible=ref(false),actionVisible=ref(false)
const detail=ref<any>(),createForm=reactive<any>({freight:0,extra:0,basis:'VALUE',supplierId:null,warehouseId:null,expectedArrivalDate:'',trackingNo:'',orderNo:'',items:[{goodsId:null,quantity:1,suggestedPrice:0}]})
const feeLabels:Record<string,string>={VALUE:'按货值',QUANTITY:'按数量',WEIGHT:'按重量'}
const hasFees=computed(()=>Number(createForm.freight)>0||Number(createForm.extra)>0)
const estimatedTotal=computed(()=>(Number(createForm.freight||0)+Number(createForm.extra||0)+createForm.items.reduce((sum:number,x:any)=>sum+Number(x.quantity||0)*Number(x.suggestedPrice||0),0)).toFixed(4))
function shares(lines:any[],charges:any,confirmed=false):string[]{
  if(!charges||!lines?.length)return []
  const scale=(n:any)=>Number(n)>0&&Number(n)<1e20?BigInt(Number(n).toFixed(4).replace('.','')):0n
  const fee=scale(charges.freight)+scale(charges.extra)
  const weights=lines.map(x=>scale(confirmed?x.confirmInput:x.quantity)*scale(charges.basis==='WEIGHT'?(confirmed?x.charge?.weightG:x.weightG):charges.basis==='VALUE'?x.suggestedPrice:1))
  const total=weights.reduce((a,b)=>a+b,0n)
  if(!total)return []
  let cum=0n,previous=0n
  return weights.map(weight=>{
    cum+=weight
    const next=(cum*fee+total/2n)/total
    const raw=(next-previous).toString().padStart(5,'0')
    previous=next
    return raw.slice(0,-4)+'.'+raw.slice(-4)
  })
}
const estimatedShares=computed(()=>shares(createForm.items,createForm))
const confirmedShares=computed(()=>shares(detail.value?.items,detail.value?.charges,true))
const receipt=reactive<{warehouseId:number|null}>({warehouseId:null})
const action=reactive<any>({warehouseId:null,goodsId:null,sourceLocationId:null,targetLocationId:null,quantity:1})
const receiptLocations=ref<any[]>([]),receiptTable=ref<any>(),receiptSelected=ref<any[]>([]),receiptExpandedRows=ref<number[]>([]),actionLocations=ref<any[]>([]),putawayLocations=ref<any[]>([]),actionType=ref<'putaway'|'move'>('putaway')
function batchFee(row:any){
  const paid=Number(row.charge.applied)
  const progress=Math.min(1,(Number(row.receivedQty)+Math.max(0,accepted(row)))/Number(row.confirmedQty))
  return Math.max(0,Number(row.charge.allocated)*progress-paid).toFixed(4)
}
const selectedReceiptTotal=computed(()=>receiptSelected.value.reduce((total:number,row:any)=>total+Math.max(0,accepted(row))*Number(row.actualUnitPrice||0),0))
const pendingKeys:Record<string,string>={}
const pendingSignatures:Record<string,string>={}
function key(operation:string,payload:unknown){const signature=JSON.stringify(payload);if(pendingSignatures[operation]!==signature){pendingKeys[operation]=crypto.randomUUID?.()??Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');pendingSignatures[operation]=signature}return pendingKeys[operation]}
function committed(operation:string){delete pendingKeys[operation];delete pendingSignatures[operation]}
let loadVersion=0
async function loadRows(showLoading=true){const version=++loadVersion;if(showLoading)loading.value=true;try{const p=new URLSearchParams();if(filterWarehouse.value)p.set('warehouseId',String(filterWarehouse.value));if(filterGoods.value)p.set('goodsId',String(filterGoods.value));const path=tab.value==='purchases'?'/purchases':tab.value==='stock'?'/stock':'/flows';const result=await api<any>(`${root}${path}${p.size?'?'+p:''}`);if(version===loadVersion){rows.value=result.items;void goodsImages.load([...lookups.goods.map((item:any)=>item.id),...result.items.map((item:any)=>item.goodsId)])}}catch(e){if(version===loadVersion&&showLoading)ElMessage.error(error(e))}finally{if(version===loadVersion)loading.value=false}}
const filteredRows=computed(()=>task.value ? rows.value.filter(row=>matchesTask(task.value!.key,row)) : rows.value)
function changeTab(){task.value=undefined;void load()}
async function load(){await loadRows()}
useWarehouseRefresh(async()=>{if(!loading.value&&!saving.value&&tab.value!=='purchases')await loadRows(false)})
async function loadLocations(which:'receipt'|'action'){const warehouseId=which==='receipt'?receipt.warehouseId:action.warehouseId;if(which==='receipt')receiptLocations.value=[];else{action.goodsId=null;action.sourceLocationId=null;action.targetLocationId=null;putawayLocations.value=[]}if(!warehouseId)return;const data=await api<any>(`${root}/${which==='receipt'?'receipt-locations':'locations'}?warehouseId=${warehouseId}`);if(which==='receipt')receiptLocations.value=data.items;else actionLocations.value=data.items}
async function loadPutawayLocations(){action.targetLocationId=null;putawayLocations.value=[];if(actionType.value!=='putaway'||!action.warehouseId||!action.goodsId)return;try{putawayLocations.value=(await api<any>(`${root}/putaway-locations?warehouseId=${action.warehouseId}&goodsId=${action.goodsId}`)).items}catch(e){ElMessage.error(error(e))}}
const canSource=computed(()=>canPurchase.value&&props.user?.permissions.includes('selection.view'))
const xp=(id:number)=>'XP-'+String(id).padStart(6,'0')
const sourceVisible=ref(false),sourceBusy=ref(false),sourceGoods=ref<any>(),sourceLine=ref<any>()
const sourceRows=ref<any[]>([]),historyRows=ref<any[]>([])
let sourceRequest=0
async function openSources(line:any){
  const seq=++sourceRequest
  sourceLine.value=line
  sourceGoods.value=lookups.goods.find((x:any)=>x.id===line.goodsId)
  sourceRows.value=[];historyRows.value=[]
  sourceVisible.value=true;sourceBusy.value=true
  try{
    const res=await api<any>(root+'/goods/'+line.goodsId+'/sources')
    if(seq!==sourceRequest)return
    sourceRows.value=res.sources
    historyRows.value=res.history
  }catch(e){if(seq===sourceRequest){sourceVisible.value=false;ElMessage.error(error(e))}}
  finally{if(seq===sourceRequest)sourceBusy.value=false}
}
const canBind=computed(()=>canSource.value&&props.user?.permissions.includes('purchase.source.bind'))
const supplierLocked=computed(()=>createForm.items.some((line:any)=>line.boundSupplierId))
const bindingVisible=ref(false),bindingSaving=ref(false),bindingSource=ref<any>(),bindingSupplier=ref<number|null>(null)
function editBinding(src:any){
  bindingSource.value=src
  bindingSupplier.value=null
  bindingVisible.value=true
}
async function saveBinding(supplierId:number|null){
  if(bindingSaving.value)return
  const src=bindingSource.value
  bindingSaving.value=true
  try{
    if(!supplierId){
      try{await ElMessageBox.confirm('解除 '+xp(src.id)+' 与 '+src.supplierName+' 的绑定？','解除绑定',{type:'warning'})}catch{return}
    }
    await api(root+'/goods/'+sourceGoods.value.id+'/sources/'+src.id+'/supplier',{
      method:'POST',body:JSON.stringify({revision:src.bindingRevision,supplierId})
    })
    bindingVisible.value=false
    if(sourceLine.value.sourceId===src.id){
      suggest(sourceLine.value)
      if(!supplierLocked.value)createForm.supplierId=null
    }
    ElMessage.success('绑定已更新，请选用报价')
    await openSources(sourceLine.value)
  }catch(e){ElMessage.error(error(e))}finally{bindingSaving.value=false}
}
function useSource(src:any){
  const row=sourceLine.value
  if(row.goodsId!==sourceGoods.value?.id||sourceBusy.value)return
  if(!Number(src.supplierEnabled))return ElMessage.warning('供应商已停用，请先更换绑定')
  if(src.supplierId){
    if(createForm.items.some((x:any)=>x!==row&&x.boundSupplierId&&x.boundSupplierId!==src.supplierId))
      return ElMessage.warning('已有其他供应商的来源，请分单采购')
    if(createForm.supplierId&&createForm.supplierId!==src.supplierId&&(!row.boundSupplierId||createForm.items.length>1))
      return ElMessage.warning('请先清除或更换当前供应商，再选用该来源')
    createForm.supplierId=src.supplierId
  }
  Object.assign(row,{weightG:src.weightG?Number(src.weightG):null,boundSupplierId:src.supplierId,bindingRevision:src.bindingRevision,sourceId:src.id,sourceUnit:src.unit,sourceQuote:src.quote,sourceSpec:src.specification,suggestedPrice:Number(src.quote)})
  sourceVisible.value=false
}
function suggest(row:any){
  delete row.weightG;delete row.boundSupplierId;delete row.bindingRevision;delete row.sourceId;delete row.sourceUnit;delete row.sourceQuote;delete row.sourceSpec
  row.suggestedPrice=Number(lookups.goods.find((x:any)=>x.id===row.goodsId)?.referencePrice||0)}
function error(e:unknown){return e instanceof Error?e.message:'操作失败'}
async function openDetail(id:number){detail.value=undefined;try{detail.value=await api<any>(`${root}/purchases/${id}`);void goodsImages.load(detail.value.items.map((line:any)=>line.goodsId),true);detailVisible.value=true}catch(e){ElMessage.error(error(e))}}
async function openConfirm(id:number){await openDetail(id);if(!detail.value)return;detail.value.items.forEach((x:any)=>{x.confirmInput=detail.value.status==='DRAFT'?x.orderedQty:(x.confirmedQty??x.orderedQty);x.reason='' });detailVisible.value=false;confirmVisible.value=true}
async function openReceipt(id:number){if(!canReceive.value)return ElMessage.warning('当前账号没有采购收货权限');try{detail.value=await api<any>(`${root}/purchases/${id}`);void goodsImages.load(detail.value.items.map((line:any)=>line.goodsId),true);const lines=receivableItems.value;if(!lines.length)return ElMessage.info('该采购单没有待收货数量');lines.forEach((x:any)=>{x.receiveQty=remainingReceiptQuantity(x);x.actualUnitPrice=Number(x.suggestedPrice||0);x.overReceiptReason='';x.receiptNote='';x.locationId=null;x.defects=0;x.wrong=0;x.ccId=null;x.tgId=null;x.qualityReason=''});receipt.warehouseId=detail.value.warehouseId;await loadLocations('receipt');const quality=canQuality.value?await api<any>(root+'/quality-bins?warehouseId='+receipt.warehouseId):{};qualityBins.value=quality.items||[];returnedBatches.value=quality.returned||[];lines.forEach((row:any)=>{const options=availableReceiptLocations(row);const own=options.filter((loc:any)=>loc.locationType!=='PENDING_PUTAWAY'&&Number(loc.assignedGoodsId)===Number(row.goodsId));const pending=options.filter((loc:any)=>loc.locationType==='PENDING_PUTAWAY');if(own.length===1&&!own[0].tooSmall)row.locationId=own[0].id;else if(!own.length&&pending.length===1&&!pending[0].tooSmall)row.locationId=pending[0].id});receiptExpandedRows.value=detail.value.items.map((x:any)=>Number(x.id));receiptSelected.value=[];receiptVisible.value=true;await nextTick();selectAllReceivable()}catch(e){ElMessage.error(error(e))}}
function remainingReceiptQuantity(row:any){return Math.max(0,Math.round((Number(row.confirmedQty)-Number(row.receivedQty))*10000)/10000)}
function canSelectReceiptLine(row:any){return Number(row.confirmedQty)>Number(row.receivedQty)}
import {receiptBins} from '../utils/receiptBins'
function availableReceiptLocations(row:any){return receiptBins(receiptLocations.value,row,receiptSelected.value,normalQty(row))}
function receiptLocationLabel(loc:any){return `${locationLabel(loc)}（${loc.locationType==='PENDING_PUTAWAY'?'共用待上架位':loc.assignedGoodsId!=null?'本货品已绑定 · 收货并上架':'空闲库位 · 收货时绑定'}）`}
function selectAllReceivable(){if(!receiptTable.value)return;receiptTable.value.clearSelection();receivableItems.value.forEach((row:any)=>receiptTable.value.toggleRowSelection(row,true))}
async function receiveAll(){if(receivableItems.value.some((r:any)=>r.wrong||r.defects||r.wrongDeliveryId))return ElMessage.warning('含异常数量时请使用确认收货已选货品');selectAllReceivable();receivableItems.value.forEach((row:any)=>row.receiveQty=remainingReceiptQuantity(row));await nextTick();await receive(true)}
async function createPurchase(){
  if(saving.value)return
  saving.value=true
  try{
    if(hasFees.value&&createForm.basis==='WEIGHT'&&createForm.items.some((x:any)=>!(x.weightG>0)))return ElMessage.warning('按重量分摊请补齐每行单份重量')
    if(hasFees.value&&!estimatedShares.value.length)return ElMessage.warning('分摊基数为零，请检查数量、货值或重量')
    const payload=JSON.parse(JSON.stringify(createForm))
    for(const line of payload.items){
      if(line.boundSupplierId&&line.boundSupplierId!==payload.supplierId)return ElMessage.warning('不同供应商请分单采购')
      delete line.sourceSpec
      delete line.boundSupplierId
    }
    if(payload.items.some((line:any)=>line.sourceId)){
      const supplier=lookups.suppliers.find((s:any)=>s.id===payload.supplierId)
      if(!supplier)return ElMessage.warning('请选择供应商')
      try{await ElMessageBox.confirm('请确认所选采购链接均属于供应商「'+supplier.supplierName+'」，且包装数量与货品一致。','核对采购来源',{type:'warning'})}catch{return}
    }
    const result=await api<any>(`${root}/purchases`,{method:'POST',body:JSON.stringify({...payload,idempotencyKey:key('create',payload)})});committed('create');ElMessage.success(`已创建 ${result.poNo}`);createVisible.value=false;createForm.freight=0;createForm.extra=0;createForm.basis='VALUE';createForm.supplierId=null;createForm.items=[{goodsId:null,quantity:1,suggestedPrice:0}];createForm.orderNo='';createForm.trackingNo='';createdNo.value=result.poNo;if(props.mobileCreate){createForm.expectedArrivalDate='';return}await load()}catch(e){ElMessage.error(error(e))}finally{saving.value=false}}
async function confirmPurchase(){saving.value=true;try{const items=detail.value.items.map((x:any)=>({itemId:x.id,confirmedQty:x.confirmInput,reason:x.reason}));await ElMessageBox.confirm(`${detail.value.poNo}\n${items.map((x:any)=>`${detail.value.items.find((line:any)=>line.id===x.itemId)?.goodsCode}：${x.confirmedQty}`).join('\n')}\n确认只更新采购确认数量，不增加库存。`,'确认采购数量');await api(`${root}/purchases/${detail.value.id}/confirm`,{method:'POST',body:JSON.stringify({idempotencyKey:key(`confirm-${detail.value.id}`,items),items})});committed(`confirm-${detail.value.id}`);ElMessage.success('已确认');confirmVisible.value=false;await load()}catch(e){if(e!=='cancel')ElMessage.error(error(e))}finally{saving.value=false}}
async function receive(all=false){
  if(saving.value)return
  if(!canReceive.value)return ElMessage.warning('当前账号没有采购收货权限')
  const lines=all?receivableItems.value:receiptSelected.value
  if(!lines.length)return ElMessage.warning('请勾选至少一条待收货明细')
  for(const line of lines){
    if(line.wrongDeliveryId&&(!line.replacementTracking||line.wrong))return ElMessage.warning('请填写补发物流单号，再次错发请另行登记')
    if(normalQty(line)<0)return ElMessage.warning('残次与错发数量之和不能超过实到总数')
    if((line.defects||line.wrong)&&!line.qualityReason)return ElMessage.warning('请填写异常原因及错发实物描述')
    if(line.defects&&!suitable(line,'CC').some(b=>b.id===line.ccId))return ElMessage.warning('请选择容量充足的 CC 库位')
    if(line.wrong&&!suitable(line,'TG').some(b=>b.id===line.tgId))return ElMessage.warning('请选择独立 TG 空箱')
    if(normalQty(line)>0&&(!line.locationId||!availableReceiptLocations(line).some((loc:any)=>loc.id===line.locationId&&!loc.tooSmall)))return ElMessage.warning(`请选择 ${line.goodsCode} 的有效收货库位`)
    if(!Number.isFinite(Number(line.receiveQty))||Number(line.receiveQty)<=0)return ElMessage.warning(`请填写 ${line.goodsCode} 的收货数量`)
    if(!Number.isFinite(Number(line.actualUnitPrice))||Number(line.actualUnitPrice)<0)return ElMessage.warning(`请填写 ${line.goodsCode} 的实际单价`)
    if(accepted(line)>remainingReceiptQuantity(line)&&!line.overReceiptReason?.trim())return ElMessage.warning(`${line.goodsCode} 收货超过确认数量，请填写超量原因`)
  }
  saving.value=true
  try{
    const payload={warehouseId:receipt.warehouseId,receiveAll:all,items:lines.map((x:any)=>({itemId:x.id,locationId:x.locationId,quantity:x.receiveQty,wrongDeliveryId:x.wrongDeliveryId||null,replacementTracking:x.replacementTracking||null,defects:x.defects||0,wrong:x.wrong||0,ccId:x.ccId,tgId:x.tgId,qualityReason:x.qualityReason,actualUnitPrice:x.actualUnitPrice,overReceiptReason:x.overReceiptReason||'',note:x.receiptNote||''}))}
    const summary=lines.map((x:any)=>{const loc=receiptLocations.value.find((l:any)=>l.id===x.locationId);return `${x.goodsCode} ${x.wrongDeliveryId?'补发 '+x.replacementTracking:''} · 实到 ${x.receiveQty} · 良品 ${normalQty(x)} · 残次 ${x.defects||0} ${qualityBins.value.find(b=>b.id===x.ccId)?.code||""} · 错发 ${x.wrong||0} ${qualityBins.value.find(b=>b.id===x.tgId)?.code||""} · 单价 ¥${Number(x.actualUnitPrice).toFixed(4)}\n库位：${normalQty(x)>0&&loc?receiptLocationLabel(loc):'—'} · 货款 ¥${(accepted(x)*Number(x.actualUnitPrice)).toFixed(4)}${x.charge?" · 预计分摊 ¥"+batchFee(x):""}`}).join('\n\n')
    await ElMessageBox.confirm(`采购单：${detail.value.poNo}\n供应商：${detail.value.supplierName}\n仓库：${detail.value.warehouseName}\n\n${summary}\n\n确认后一次提交所选明细及新增库位绑定。`,all?'全部按采购单确认收货':'确认勾选货品收货',{confirmButtonText:'确认收货',cancelButtonText:'返回核对'})
    const operation=`receive-${detail.value.id}`
    const result=await api<any>(`${root}/purchases/${detail.value.id}/receipts`,{method:'POST',body:JSON.stringify({...payload,idempotencyKey:key(operation,payload)})})
    committed(operation)
    ElMessage.success(`已登记 ${result.items.length} 项，${statusText(result.status)}`)
    receiptVisible.value=false
    await load()
  }catch(e){if(e!=='cancel'&&e!=='close')ElMessage.error(error(e))}finally{saving.value=false}
}
function openAction(type:'putaway'|'move'){actionType.value=type;action.targetLocationId=null;putawayLocations.value=[];actionVisible.value=true;if(type==='putaway')void loadPutawayLocations()}
async function submitAction(){if(saving.value)return;if(!action.warehouseId||!action.goodsId||!action.sourceLocationId||!action.targetLocationId)return ElMessage.warning('请选择仓库、货品、来源位和目标位');if(actionType.value==='putaway'&&!putawayLocations.value.some((x:any)=>x.id===action.targetLocationId))return ElMessage.warning('请选择本货品已绑定位或符合条件的空闲位');saving.value=true;try{const warehouse=lookups.warehouses.find((x:any)=>x.id===action.warehouseId);const goods=lookups.goods.find((x:any)=>x.id===action.goodsId);const source=actionLocations.value.find((x:any)=>x.id===action.sourceLocationId);const target=(actionType.value==='putaway'?putawayLocations.value:actionLocations.value).find((x:any)=>x.id===action.targetLocationId);const binds=actionType.value==='putaway'&&Number(target?.assignmentCount)===0;await ElMessageBox.confirm(`仓库：${warehouse?.warehouseName||'—'}\n货品：${goods?.goodsCode||'—'}\n来源位：${locationLabel(source)}\n目标位：${locationLabel(target)}${binds?'（完成上架时绑定本货品）':''}\n数量：${action.quantity}\n同仓作业保持仓库总量不变。`,'提交库存作业');const result=await api<any>(`${root}/${actionType.value==='putaway'?'putaway':'moves'}`,{method:'POST',body:JSON.stringify({...action,idempotencyKey:key(actionType.value,action)})});committed(actionType.value);ElMessage.success(`已生成作业单 #${result.documentId}${result.bindingCreated?'；空闲位已同步绑定本货品':''}`);actionVisible.value=false;await load()}catch(e){if(e!=='cancel'&&e!=='close')ElMessage.error(error(e))}finally{saving.value=false}}
onMounted(async()=>{try{Object.assign(lookups,await api<any>(`${root}/lookups`));void goodsImages.load(lookups.goods.map((item:any)=>item.id));if(!props.mobileCreate)await load()}catch(e){ElMessage.error(error(e))}})
</script>
<style scoped>
.phone-line{display:grid;gap:14px;padding:16px 12px;background:#f4f7fb;border-radius:12px;margin:12px 0;grid-template-columns:minmax(0,1fr)}
.phone-line label{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:6px}
.cost-fields{display:flex;align-items:center;gap:18px;flex-wrap:wrap;background:#f1f6fb;padding:16px;margin:12px 0;border-radius:8px}
.cost-fields label{display:grid;gap:6px}.cost-fields strong{margin-left:auto;color:#165e91}
.receipt-toolbar,.receipt-footer{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin:16px 0}
.receipt-toolbar>span,.receipt-footer>span{color:#606266;font-size:13px}
.receipt-line-fields{display:grid;grid-template-columns:1fr 1fr;gap:16px 24px;padding:18px 28px;background:#f7f9fc}
.receipt-line-fields label{display:flex;flex-direction:column;gap:8px;color:#404650;font-size:13px}
.receipt-line-fields :deep(.el-input-number){width:100%}
.receipt-note{grid-column:1/-1}.receipt-line-fields small{color:#b45309}.receipt-complete{padding:18px 28px;color:#909399}
.goods-option{display:flex;align-items:center;gap:10px}.goods-option small{display:block;color:#909399}
.receipt-footer{margin:0;text-align:left}
@media(max-width:680px){.receipt-line-fields{grid-template-columns:1fr;padding:14px}.receipt-note{grid-column:auto}}
</style>
