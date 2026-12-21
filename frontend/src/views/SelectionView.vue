<template>
  <section :class="mobileEntry?'phone-selection':'master-page'">
    <template v-if="!mobileEntry">
    <el-dialog v-model="formulaOpen" title="通用定价公式" width="min(520px,94vw)" append-to-body>
      <p>每个规格可单独修改利润。默认公式只提供初始值，规格模板优先。折扣填 1 表示不打折。</p>
      <el-select v-model="chosen" style="width:100%">
        <el-option v-for="x in defaults" :key="x.id" :label="ruleLabel(x)" :value="x.id"/>
      </el-select>
      <el-button type="primary" style="margin-top:12px" :disabled="!chosen||chosen===defaultId" :loading="savingRule" @click="setDefault">设为默认</el-button>
      <el-button :disabled="!chosen" @click="copyRule">复制并修改</el-button>
      <el-divider>新增公式</el-divider>
      <el-form label-position="top">
        <el-form-item label="公式名称"><el-input v-model.trim="formula.name" maxlength="60" placeholder="例如 日常七折"/></el-form-item>
        <el-form-item label="新增规格的初始利润（元）"><el-input-number v-model="formula.targetProfit" :min="0" :precision="4" :controls="false"/></el-form-item>
        <el-form-item label="折扣（0 到 1，不含 0）"><el-input-number v-model="formula.factor" :min="0.000001" :max="1" :precision="6" :controls="false"/></el-form-item>
      </el-form>
      <el-button :loading="savingRule" @click="createRule">保存并选中</el-button>
    </el-dialog>
    <div class="management-head">
      <div><div class="eyebrow">PRODUCT DATA <span>/</span> SELECTION</div>
        <h1>选品中心</h1><p>从采购链接建立候选记录。先核对规格、店铺和定价，再采集与处理图片。最终审核通过后才生成店铺 SKU 和草稿任务。</p>
      </div>
      <el-button v-if="user?.permissions.includes('pricing.rules')&&user?.permissions.includes('pricing.quote')" @click="openFormula">定价公式</el-button>
      <el-button v-if="edit&&user?.permissions.includes('menu.mobile')" @click="showQr">手机选品</el-button>
      <el-button v-if="edit" type="primary" @click="importing=true;results=[];links=''">＋ 录入链接</el-button>
    </div>
    <div class="master-toolbar">
      <el-radio-group v-model="status" @change="search">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="DRAFT">草稿</el-radio-button>
        <el-radio-button value="READY">待审核</el-radio-button>
        <el-radio-button value="APPROVED">已建档</el-radio-button>
        <el-radio-button value="PENDING_BIN">待分配主位</el-radio-button>
      </el-radio-group>
      <el-input v-model="q" clearable maxlength="300" style="max-width:400px" placeholder="XP 编号、货品编码、商品 ID、标题、品类或负责人" @clear="search" @keyup.enter="search"/>
      <el-button @click="search">查询</el-button>
    </div>
    <el-dialog v-model="qrOpen" @opened="drawQr" title="手机选品" width="min(400px,94vw)">
      <p>扫码或在手机浏览器打开下方链接，登录后填写。</p>
      <canvas ref="qr" style="display:block;margin:auto"></canvas>
      <a :href="mobileUrl" target="_blank" rel="noopener" style="overflow-wrap:anywhere">{{mobileUrl}}</a>
    </el-dialog>
    </template>
    <div v-else-if="!drawer"><p>{{mobileResult||'正在读取选品资料…'}}</p>
      <van-button v-if="mobileResult" block type="primary" @click="startMobile">打开新表单</van-button>
    </div>
    <div class="workspace" style="min-width:0" :class="{split:drawer&&!mobileEntry}">
    <template v-if="!mobileEntry">
    <div style="min-width:0">
    <el-table scrollbar-always-on @sort-change="changeSort" :data="rows" v-loading="loading" empty-text="暂无符合条件的选品" stripe max-height="calc(100vh - 310px)">
      <el-table-column label="选品编号" prop="code" sortable="custom" width="152" fixed><template #default="{row}">
        <el-button link type="primary" @click="open(row)">{{row.code}}</el-button>
      </template></el-table-column>
      <el-table-column v-if="user?.permissions.includes('menu.images')" label="采购参考图" width="112">
        <template #default="{row}"><button v-if="row.reference" class="picture" @click="preview=row.reference"><ImageAssetPicture :asset="row.reference" thumbnail/></button><span v-else>—</span></template>
      </el-table-column>
      <el-table-column label="商品 / 来源" min-width="235"><template #default="{row}">
        <strong>{{row.title||'待补充标题'}}</strong><div class="en">{{row.englishTitle}}</div>
        <a :href="row.url" target="_blank" rel="noopener noreferrer">{{source(row)}} ↗</a>
      </template></el-table-column>
      <el-table-column label="货品 / 主位" min-width="148"><template #default="{row}">
        <b>{{row.goodsCode||'—'}}</b>
        <div v-if="Number(row.sourceOnly)">已追加来源</div><div v-else-if="row.goodsCode">{{row.warehouseName}} · {{Number(row.pendingBin)?'待分配':'已绑定'}}</div>
      </template></el-table-column>
      <el-table-column label="品类" prop="category" min-width="110"/>
      <el-table-column label="采购规格" prop="specification" min-width="140" show-overflow-tooltip/>
      <el-table-column label="采购价（元）" min-width="115"><template #default="{row}">{{row.price??'—'}}</template></el-table-column>
      <el-table-column label="候选规格" width="100"><template #default="{row}">{{row.specCount}} 款</template></el-table-column>
      <el-table-column label="负责人" prop="owner" width="110"/>
      <el-table-column label="状态" width="100"><template #default="{row}">
        <el-tag :type="row.status==='READY'?'warning':'info'">{{row.status==='READY'?(row.imageStage==='PROCESSED'?'待审核':'待处理'):row.status==='APPROVED'?'已建档':'草稿'}}</el-tag>
      </template></el-table-column>
      <el-table-column label="图片 / 草稿" width="152"><template #default="{row}">
        {{row.status==='APPROVED'&&row.imageStage&&!Number(row.sourceOnly)?(Number(row.pendingDrafts)?'待存草稿 · '+row.pendingDrafts+' 店':'已保存平台草稿'):stageName(row.imageStage)}}
      </template></el-table-column>
      <el-table-column label="更新日期" width="128"><template #default="{row}">{{row.updatedAt?.slice(0,10)}}</template></el-table-column>
      <el-table-column label="操作" width="116" :fixed="drawer?false:'right'"><template #default="{row}">
        <el-button link type="primary" @click="open(row)">{{edit&&row.status==='DRAFT'?'编辑':canReview&&row.status==='READY'?'审核':'查看'}}</el-button>
        <el-button v-if="edit&&row.status==='DRAFT'" link type="danger" :disabled="busy" @click="removeDraft(row)">删除</el-button>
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
    </div>
    </template>
    <aside v-if="drawer" class="editor">
      <h3>{{draft.code}} · 选品资料</h3>
      <div v-if="draft.status==='READY'" class="flow">
        <strong>{{stageName(draft.imageStage)}}</strong>
        <p v-if="draft.imageFolder">本地目录 · {{draft.imageFolder}}</p>
        <p v-if="!draft.imageStage">旧待审资料请撤回为草稿，核对定价后重新提交。</p>
        <template v-if="user?.permissions.includes('selection.robot')&&['PENDING','COLLECTED'].includes(draft.imageStage)">
          <p>影刀可自动回传。人工补录前请核对本地文件，确认图片已实际完成对应步骤。</p>
          <el-input v-model.trim="folder" placeholder="图片所在的本地文件夹" maxlength="500"/>
          <el-button :disabled="busy||!folder" @click="markImages">{{draft.imageStage==='PENDING'?'确认已采集到本地':'确认图片处理完成'}}</el-button>
        </template>
        <el-button :disabled="busy" @click="refreshFlow">刷新图片状态</el-button>
      </div>
      <div class="flow" v-if="draft.tasks?.length"><div v-for="task in draft.tasks" :key="task.id">{{task.shopName}} · {{task.draftId?'已存草稿 '+task.draftId:'等待影刀保存草稿'}}</div></div>
      <el-form v-if="mobileEntry" label-position="top"><el-form-item required label="采购链接"><el-input type="textarea" v-model.trim="draft.url" :disabled="busy" maxlength="2048" placeholder="粘贴商品链接"/></el-form-item></el-form>
      <a v-else-if="draft.url" :href="draft.url" target="_blank" rel="noopener noreferrer">打开采购来源 · {{source(draft)}} ↗</a>
      <p v-if="draft.status==='READY'&&(!draft.specs?.length||draft.shops?.length===0)" class="hint">待审资料缺少规格或店铺，请先撤回补齐。</p>
      <el-alert v-if="Number(draft.sourceOnly)" type="success" :closable="false" :title="draft.goodsCode+' · 已追加采购来源，目标店铺和规格仅作选品记录'"/>
      <el-alert v-else-if="draft.goodsCode" type="success" :closable="false"
        :title="draft.goodsCode+' · '+draft.warehouseName+(Number(draft.pendingBin)?' · 请在货品库位绑定中分配同名日常主位':' · 已绑定主位')"/>
      <section v-if="draft.sources?.length">
        <h3>同款采购来源 · {{draft.sources.length}} 条</h3>
        <el-table :data="draft.sources" max-height="240">
          <el-table-column label="采购链接" width="140"><template #default="{row}">
            <a :href="row.url" target="_blank" rel="noopener noreferrer">{{row.code}} ↗</a>
          </template></el-table-column>
          <el-table-column v-if="user?.permissions.includes('warehouse.goods.purchase')" label="当前供应商" min-width="120">
            <template #default="{row}">{{row.supplierName||'未绑定'}}</template>
          </el-table-column>
          <el-table-column prop="title" label="标题" show-overflow-tooltip/>
          <el-table-column prop="specification" label="采购规格" show-overflow-tooltip/>
          <el-table-column prop="price" label="报价（元）" width="120"/>
        </el-table>
        <el-button v-if="draft.goods && canExpand" type="primary" plain @click="sales?.open(draft.goods)">销售规格与扩店</el-button>
      </section>
      <details v-if="draft.reviews?.length" open>
        <summary>审核记录</summary>
        <p v-for="(r,i) in draft.reviews" :key="i">{{r.reviewedAt}} · {{r.reviewer}} · {{r.decision==='RETURN'?'退回':'通过'}} {{r.reason}}</p>
      </details>
      <el-form label-position="top" :disabled="!writable||busy" style="margin-top:20px">
        <el-form-item label="中文标题"><el-input v-model="draft.title" maxlength="300"/></el-form-item>
        <el-form-item label="英文标题"><el-input v-model="draft.englishTitle" type="textarea" maxlength="500"/></el-form-item>
        <el-form-item label="货品品类"><el-select v-model="draft.categoryId" filterable clearable @change="loadTemplates">
          <el-option v-for="g in categories" :key="g.id" :value="g.id" :label="g.code+' · '+g.name"/>
        </el-select></el-form-item>
        <div v-if="writable && draft.categoryId" class="template-bar">
          <el-select v-model="templateId" filterable clearable placeholder="选择本品类的规格模板" style="flex:1;min-width:190px">
            <el-option v-for="t in templates" :key="t.id" :value="t.id" :label="t.data.name+' · '+t.data.specification"/>
          </el-select>
          <el-button :disabled="!templateId" @click="templateAction('apply')">套用</el-button>
          <template v-if="user?.permissions.includes('selection.templates.manage')">
            <el-button @click="templateAction('create')">存为模板</el-button>
            <el-button link type="danger" :disabled="!templateId" @click="templateAction('archive')">停用</el-button>
          </template>
        </div>
        <el-form-item label="采购规格"><el-input v-model="draft.specification" maxlength="300" placeholder="例如 500 贴 / 卷"/></el-form-item>
        <el-form-item label="采购单价（元）"><el-input-number v-model="draft.price" :precision="4" :min="0" :controls="false"/></el-form-item>
        <template v-if="draft.packing">
          <div class="review-grid">
            <el-form-item label="采购单位"><el-input v-model.trim="draft.packing.unit" placeholder="卷" maxlength="32"/></el-form-item>
            <el-form-item label="每采购单位内含数量"><el-input-number v-model="draft.packing.pieces" :precision="0" :min="1" :max="1000000" :controls="false" placeholder="500"/></el-form-item>
            <el-form-item label="内含单位"><el-input v-model.trim="draft.packing.pieceUnit" placeholder="贴" maxlength="16"/></el-form-item>
          </div>
          <p v-if="draft.packing.weightG" class="hint">原采购单位重量 {{draft.packing.weightG/1000}} kg，仅供参考。</p>
          <p v-if="draft.packing.lengthCm||draft.packing.widthCm||draft.packing.heightCm" class="hint">历史采购单位尺寸（cm）为 {{draft.packing.lengthCm??'—'}} × {{draft.packing.widthCm??'—'}} × {{draft.packing.heightCm??'—'}}，仅供核对，不自动套用到销售规格。</p>
          <p class="hint">每个销售 SKU 单独填写实测重量（kg）及尺寸，重量不随用量换算。内含数量用于换算展示，不改变库存单位。</p>
        </template>
        <el-divider content-position="left">销售规格与采购成本</el-divider>
        <template v-if="writable&&user?.permissions.includes('pricing.quote')">
          <el-form-item label="定价公式 ·（采购成本 + 各规格利润）÷ 折扣">
            <el-select v-model="draft.ruleId" @change="useRule" @visible-change="(v:boolean)=>v&&loadRules()">
              <el-option v-for="x in rules" :key="x.id" :value="x.id" :label="ruleLabel(x)"/>
            </el-select>
          </el-form-item>
          <el-form-item label="折扣（可选，可输入小数后回车，所有规格共用）">
            <el-select :model-value="draft.factor" filterable allow-create default-first-option clearable placeholder="不打折" @change="setFactor">
              <el-option v-for="x in factors" :key="x" :value="x" :label="x===1?'不打折（1）':String(x)"/>
            </el-select>
          </el-form-item>
          <el-button v-if="templateId&&user?.permissions.includes('selection.templates.manage')" @click="bindPrice">绑定至所选规格模板</el-button>
          <el-button v-if="draft.overrides?.length" @click="draft.overrides=[]">清除手动改价</el-button>
          <p class="hint">切换公式会重新填入初始利润和折扣。只改折扣会保留各行利润。自动价向上取到分，手动供货价优先。</p>
          <p v-if="estimateError" style="color:#b53923">{{estimateError}}</p>
        </template>
        <div class="variants" v-for="(spec,i) in draft.specs" :key="i">
          <el-form-item label="规格后缀"><el-input v-model.trim="spec.suffix" placeholder="如 1Roll" maxlength="32"/></el-form-item>
          <el-form-item label="消耗采购单位"><el-input-number style="width:100%" v-model="spec.units" :min="0.0001" :precision="4" :controls="false"/></el-form-item>
          <el-form-item label="采购成本（元）"><div><b>{{cost(draft.price,spec.units)}}</b>
            <div v-if="spec.units && draft.packing?.pieces && draft.packing.pieceUnit" class="hint">共 {{multiply(spec.units,draft.packing.pieces)}} {{draft.packing.pieceUnit}}</div>
          </div></el-form-item>
          <el-form-item v-if="user?.permissions.includes('pricing.quote')" label="利润（元）">
            <el-input-number v-if="writable" v-model="spec.profit" style="width:100%" :precision="4" :min="0" :max="9999999999.9999" :controls="false" placeholder="填写利润"/>
            <span v-else>{{supplyFor(spec)?.targetProfit??'—'}}<br/>折扣 {{supplyFor(spec)?.discount??'—'}}</span>
          </el-form-item>
          <el-form-item label="自动定价">
            <b>{{supplyFor(spec)?.suggested??'—'}}</b>
          </el-form-item>
          <el-form-item label="供货价（元）">
            <el-input-number v-if="writable&&user?.permissions.includes('pricing.quote')" style="width:100%" :model-value="overrideFor(common(spec))??supplyFor(spec)?.suggested" @change="(v:number|null|undefined)=>changePrice(common(spec),v)" :min="0.01" :precision="2" :controls="false" placeholder="自动"/>
            <b v-else>{{supplyFor(spec)?.price??'—'}}</b>
            <el-button v-if="writable&&overrideFor(common(spec))!=null" link type="primary" @click="changePrice(common(spec),null)">恢复自动价</el-button>
          </el-form-item>
          <el-button link type="danger" @click="removeSpec(i)">移除</el-button>
          <div class="dimensions">
            <el-form-item label="SKU 重量（kg）"><el-input-number style="width:100%" v-model="spec.weightKg" :min="0.0001" :max="99999999.9999" :precision="4" :controls="false" placeholder="如 0.048"/></el-form-item>
            <el-form-item v-for="field in measures.slice(0,3)" :key="field.key" :label="field.label">
              <el-input-number style="width:100%" v-model="spec[field.key]" :min="0.001" :max="1000000" :precision="3" :controls="false" placeholder="选填"/>
            </el-form-item>
          </div>
        </div>
        <el-button v-if="writable" :disabled="draft.specs?.length>=100" @click="addSpec()">＋ 添加销售规格</el-button>
        <p class="hint">采购成本按采购单价 × 消耗量计算，不含运费和平台费用。后缀限英文字母及数字。</p>
        <el-form-item v-if="draft.options" label="上架店铺（可多选）">
          <el-select v-model="draft.shops" multiple filterable placeholder="选择一个或多个店铺">
            <el-option v-for="shop in draft.options" :key="shop.id" :value="shop.id" :disabled="!Number(shop.enabled)"
              :label="shop.name+' · '+(shop.prefix||'前缀待配置')+(Number(shop.enabled)?'':'（已停用）')"/>
          </el-select>
        </el-form-item>
        <p v-else>需要店铺查看权限才能设置目标店铺和提审。</p>
        <section v-if="prices.length&&(!writable||draft.overrides?.some((x:any)=>x.shopId>0))" class="flow">
          <h3>{{writable?'历史店铺单独改价优先，可清空恢复规格供货价':'各店铺上架价格（元）'}}</h3>
          <div v-for="line in prices" :key="line.shopId+':'+line.suffix" class="price-row">
            <span>{{shopName(line.shopId)}} · {{line.suffix}}<br/>自动价 ¥{{line.suggested}}</span>
            <el-input-number v-if="writable" :model-value="overrideFor(line)" @update:model-value="(v:number|undefined|null)=>changePrice(line,v)" :min="0.01" :precision="2" :controls="false" :placeholder="String(line.suggested)"/>
            <strong>¥{{writable?(overrideFor(line)??overrideFor(common(line))??line.suggested):line.price}}</strong>
          </div>
        </section>
        <el-form-item label="备注"><el-input v-model="draft.notes" type="textarea" :rows="4" maxlength="1000" show-word-limit/></el-form-item>
      </el-form>
      <el-divider content-position="left">选品素材</el-divider>
      <template v-if="draft.photos">
        <p class="hint">共 {{draft.photos.length}} / 20 张。上传后图片立即进入图片库，保存草稿或提交后才关联选品。移除关联保留原图。</p>
        <div class="photo-grid">
          <section v-for="kind in kinds" :key="kind.key">
            <strong>{{kind.label}}</strong>
            <div class="photo-tools" v-if="writable">
              <label v-if="user?.permissions.includes('button.images.manage')" class="upload">上传图片
                <input hidden type="file" multiple accept="image/jpeg,image/png,image/gif" :disabled="busy" @change="upload($event,kind.key)"/>
              </label>
              <el-button link type="primary" :disabled="busy" @click="attach(kind.key)">关联图片库 ID</el-button>
            </div>
            <button v-if="writable && user?.permissions.includes('button.images.manage')" type="button"
              class="paste-zone" @paste="paste($event,kind.key)" @click="($event.currentTarget as HTMLElement).focus()">
              点击此处，按 Ctrl + V 粘贴{{kind.label}}
            </button>
            <div v-for="photo in draft.photos.filter((x:any)=>x.purpose===kind.key)" :key="photo.id" class="tile">
              <button class="picture" @click="preview=photo"><ImageAssetPicture :asset="photo" thumbnail/></button>
              #{{photo.id}} {{photo.status==='ACTIVE'?'':'已停用'}}
              <el-button link type="danger" v-if="writable" :disabled="busy" @click="draft.photos.splice(draft.photos.indexOf(photo),1)">移除</el-button>
            </div>
          </section>
        </div>
      </template>
      <p v-else>需要图片库权限才能查看和关联图片。</p>
      <template v-if="canReview && draft.status==='READY'">
        <el-divider content-position="left">人工审核</el-divider>
        <el-radio-group v-if="canLink" v-model="linkExisting" :disabled="busy">
          <el-radio-button :value="false">新建货品</el-radio-button>
          <el-radio-button :value="true">关联已有货品</el-radio-button>
        </el-radio-group>
        <el-form label-position="top" :disabled="busy">
          <el-form-item label="审核意见（退回必填）"><el-input v-model="review.reason" maxlength="500" type="textarea"/></el-form-item>
          <template v-if="linkExisting">
            <p>仅追加采购来源，不修改原货品价格、主图、库存、库位或 SKU。请核对包装规格与采购单位，扩店可在关联后单独操作。</p>
            <el-input v-model.trim="keyword" placeholder="搜索同品类货品编码或名称，最多显示 30 条" @input="selected=null;matches=[]" @keyup.enter.prevent="findGoods">
              <template #append><el-button @click="findGoods">查询</el-button></template>
            </el-input>
            <el-table :data="matches" max-height="250" empty-text="请输入关键词查询启用且未淘汰的正式货品">
              <el-table-column prop="goodsCode" label="编码" width="120"/>
              <el-table-column prop="goodsName" label="货品"/>
              <el-table-column prop="specification" label="规格"/>
              <el-table-column prop="unit" label="单位" width="65"/>
              <el-table-column prop="price" label="参考价"/>
              <el-table-column width="80"><template #default="{row}"><el-button link type="primary" @click="selected=row">{{selected?.id===row.id?'已选择':'选择'}}</el-button></template></el-table-column>
            </el-table>
          </template>
          <div v-else class="review-grid">
            <el-form-item label="主位仓库"><el-select v-model="review.warehouseId">
              <el-option v-for="w in draft.warehouses" :key="w.id" :value="w.id" :label="w.name"/>
            </el-select></el-form-item>
            <el-form-item label="采购单位"><el-input v-model.trim="review.unit" :disabled="!!draft.packing?.unit||busy" maxlength="32" placeholder="卷、包、个"/></el-form-item>
            <el-form-item v-for="s in review.shops" :key="s.id" :label="s.name+' · 店铺前缀'">
              <el-input v-model.trim="s.prefix" maxlength="16" :disabled="s.fixed||busy" placeholder="例如 A，确认后固定"/>
            </el-form-item>
          </div>
        </el-form>
        <p v-if="!linkExisting" class="hint">将新建 1 个货品、{{draft.specs.length}} 个内部 SKU、{{draft.specs.length*review.shops.length}} 条店铺映射。首张采购参考图作为货品和 SKU 主图，无参考图时使用首张成图。无空闲同名日常主位时转待分配。不会入库或发布。</p>
      </template>
      <div class="edit-actions">
        <el-button :disabled="busy" v-if="!mobileEntry" @click="closeEditor">关闭</el-button>
        <template v-if="edit && draft.status==='DRAFT'">
          <el-button :disabled="busy" @click="save('SAVE')">保存草稿</el-button>
          <el-button type="primary" :disabled="!draft.options" :loading="busy" @click="save('SUBMIT')">保存并提交采集</el-button>
        </template>
        <el-button v-else-if="edit && !busy && draft.status==='READY'" :loading="busy" @click="save('WITHDRAW')">撤回为草稿</el-button>
        <template v-if="canReview && draft.status==='READY'">
          <el-button type="warning" :disabled="busy||!review.reason.trim()" @click="decide('RETURN')">退回修改</el-button>
          <el-button v-if="linkExisting" type="primary" :loading="busy" :disabled="!selected||draft.imageStage!=='PROCESSED'" @click="addSource">通过并追加来源</el-button>
          <el-button v-else type="primary" :loading="busy" :disabled="!user?.permissions.includes('pricing.quote')||!review.unit||!review.warehouseId||draft.imageStage!=='PROCESSED'||!review.shops.length||!draft.specs.length||review.shops.some((s:any)=>!s.prefix)" @click="decide('APPROVE')">通过并建档</el-button>
        </template>
      </div>
    </aside>
    </div>
    <el-dialog v-model="unsaved" title="选品资料尚未保存" width="min(470px,95vw)">
      {{draft.code}} 有修改。关闭此提示可继续编辑。
      <template #footer>
        <el-button @click="unsaved=false">关闭</el-button>
        <el-button @click="resumeEdit('SAVE')">保存草稿</el-button>
        <el-button type="primary" :disabled="!draft.options" @click="resumeEdit('SUBMIT')">保存并提交采集</el-button>
      </template>
    </el-dialog>
    <SalesSpecs ref="sales"/>
    <el-dialog :model-value="!!preview" title="查看素材" append-to-body width="min(900px,95vw)" @close="preview=null">
      <ImageAssetPicture v-if="preview" :asset="preview" style="height:68vh"/>
    </el-dialog>
  </section>
</template>
<script setup lang="ts">
import {computed,onMounted,ref,nextTick,watch} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import ImageAssetPicture from '../components/ImageAssetPicture.vue'
import {api,type AuthUser} from '../api'
const props=defineProps<{user?:AuthUser;mobileEntry?:boolean}>()
const edit=computed(()=>props.user?.permissions.includes('selection.edit'))
const canReview=computed(()=>props.user?.permissions.includes('selection.approve'))
import SalesSpecs from '../components/SalesSpecs.vue'
const sales=ref<InstanceType<typeof SalesSpecs>>()
const allowed=(keys:string[])=>keys.every(key=>props.user?.permissions.includes(key))
const canLink=computed(()=>allowed(['master.goods.view','button.goods.manage']))
const canExpand=computed(()=>canLink.value&&allowed(['master.skus.view','master.compositions.view','button.compositions.manage','master.shops.view','master.mappings.view','master.data.manage']))
const linkExisting=ref(false),keyword=ref(''),selected=ref<any>(),matches=ref<any[]>([])
async function findGoods(){
  if(busy.value||!keyword.value)return
  busy.value=true
  selected.value=null
  matches.value=[]
  try{
    matches.value=await api<any[]>('/api/selection/'+draft.value.id+'/matches?q='+encodeURIComponent(keyword.value))
    if(!matches.value.length)ElMessage.info('未找到同品类可关联货品')
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function addSource(){
  if(!selected.value||busy.value)return
  busy.value=true
  const {id:goodsId,goodsCode,goodsName,unit}=selected.value
  try{
    try{await ElMessageBox.confirm('请确认同款且每'+unit+'的包装一致。将追加到 '+goodsCode+' '+goodsName+'，通过后无法撤回。','确认采购来源',{type:'warning'})}catch{return}
    const body=JSON.stringify({revision:draft.value.revision,goodsId,goodsCode,unit,reason:review.value.reason})
    await api('/api/selection/'+draft.value.id+'/source',{method:'POST',body})
    drawer.value=false
    ElMessage.success('已追加来源至 '+goodsCode)
    await load(page.value)
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
const review=ref<any>({})
async function decide(decision:string){
  if(busy.value)return
  busy.value=true
  try{
    if(decision==='APPROVE'){
      try{await ElMessageBox.confirm('确认建档并固定店铺前缀？通过后无法撤回。','审核 '+draft.value.code,{type:'warning'})}catch{return}
    }
    const shops=review.value.shops.map(({id,prefix}:any)=>({id,prefix}))
    const body=JSON.stringify({...review.value,decision,revision:draft.value.revision,shops})
    const result=await api<any>('/api/selection/'+draft.value.id+'/review',{method:'POST',body})
    drawer.value=false
    ElMessage.success(result.goodsCode?result.goodsCode+(result.assigned?' 已绑定主位':' 待分配主位'):'已退回草稿')
    await load(page.value)
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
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
    const res=await api<any>('/api/selection?'+new URLSearchParams({sort:sort.value,page:String(n),q:q.value,status:status.value}))
    if(seq!==request)return
    if(n>1&&!res.items.length){await load(1);return}
    page.value=n;rows.value=res.items;total.value=res.total;categories.value=res.categories
  }catch(e){ElMessage.error((e as Error).message)}
  finally{if(seq===request)loading.value=false}
}
function search(){void load(1)}
const rules=ref<any[]>([]),folder=ref(''),quotes=ref<any[]>([]),estimateError=ref(''),estimating=ref(false)
const stageName=(stage:string)=>({PENDING:'待采集图片',COLLECTED:'已采集 · 待处理',PROCESSED:'图片已处理'} as Record<string,string>)[stage]||'—'
const shopName=(id:number)=>draft.value.options?.find((s:any)=>s.id===id)?.name||('店铺 '+id)
const supplies=ref<any[]>([])
const common=(spec:any)=>({shopId:0,suffix:spec.suffix})
function supplyFor(spec:any){
  return (writable.value?supplies.value:draft.value.snapshot?.supply)?.find((x:any)=>x.suffix===spec.suffix)
}
const formulaOpen=ref(false),savingRule=ref(false),chosen=ref<number>()
const formula=ref({name:'',targetProfit:2,factor:0.7})
const defaults=computed(()=>rules.value.filter(x=>x.id===-1||(!Number(x.fixedCost)&&x.rounding==='CENT')))
const factors=computed(()=>Array.from(new Set([1,0.9,0.85,0.8,0.75,0.7,0.65,0.6,0.5,...rules.value.map(x=>Number((x.discount/100).toFixed(6))),Number(draft.value.factor||1)])).sort((a,b)=>b-a))
function setFactor(value:unknown){
  const n=value==null||value===''?1:Number(value)
  if(!(n>0&&n<=1&&Number(n.toFixed(6))===n)){
    ElMessage.warning('折扣应大于 0 且不超过 1，最多六位小数，已保留原折扣')
  }else draft.value.factor=n
}
function ruleForDraft(){return rules.value.find(x=>x.id===draft.value.ruleId)}
function fillPricing(saved?:any){
  const rule=ruleForDraft()
  draft.value.factor=saved?.factor??(rule?Number((rule.discount/100).toFixed(6)):1)
  for(const spec of draft.value.specs||[]){
    spec.profit=(saved?.profits&&Object.prototype.hasOwnProperty.call(saved.profits,spec.suffix)?saved.profits[spec.suffix]:rule?.targetProfit)
  }
}
function useRule(){fillPricing()}
function pricingFields(){
  const d=draft.value
  return d.ruleId?{ruleId:d.ruleId,packaging:0,factor:d.factor??1,profits:Object.fromEntries(d.specs.map((x:any)=>[x.suffix,x.profit??null]))}:{}
}
const defaultId=computed(()=>rules.value.find(x=>x.isDefault)?.id)
const ruleLabel=(x:any)=>x.name+' · 初始利润 '+x.targetProfit+' 元 · 折扣 '+Number((x.discount/100).toFixed(6))+(x.isDefault?'（默认）':'')
async function openFormula(){
  await loadRules()
  chosen.value=defaultId.value
  formulaOpen.value=true
}
function copyRule(){
  const rule=defaults.value.find(x=>x.id===chosen.value)
  if(rule)formula.value={name:'',targetProfit:Number(rule.targetProfit),factor:Number((rule.discount/100).toFixed(6))}
}
async function createRule(){
  const {name,targetProfit,factor}=formula.value
  if(!name||targetProfit==null||!factor)return ElMessage.warning('请补齐名称、利润和折扣')
  savingRule.value=true
  try{
    const body=JSON.stringify({name,targetProfit,discount:Number((factor*100).toFixed(4)),fixed:0,rounding:'CENT',previous:null})
    chosen.value=await api<number>('/api/pricing/rules',{method:'POST',body})
    await loadRules()
    formula.value.name=''
    ElMessage.success('已保存，可点击“设为默认”用于新选品')
  }catch(e){ElMessage.error((e as Error).message)}finally{savingRule.value=false}
}
async function setDefault(){
  savingRule.value=true
  try{
    await api('/api/selection/flow/default',{method:'POST',body:JSON.stringify({ruleId:chosen.value})})
    await loadRules()
    ElMessage.success('默认公式已更新')
    formulaOpen.value=false
  }catch(e){ElMessage.error((e as Error).message)}finally{savingRule.value=false}
}
const prices=computed(()=>writable.value?quotes.value:draft.value.snapshot?.lines||[])
function overrideFor(line:any){return draft.value.overrides?.find((x:any)=>x.shopId===line.shopId&&x.suffix===line.suffix)?.price}
function changePrice(line:any,price:number|undefined|null){
  const rest=draft.value.overrides.filter((x:any)=>x.shopId!==line.shopId||x.suffix!==line.suffix)
  if(price!=null)rest.push({shopId:line.shopId,suffix:line.suffix,price})
  draft.value.overrides=rest
}
async function loadRules(){
  if(!props.user?.permissions.includes('pricing.quote'))return
  try{rules.value=await api<any[]>('/api/selection/flow/rules')}catch(e){ElMessage.error((e as Error).message)}
}
async function refreshFlow(){
  const id=draft.value.id
  try{
    const data=await api<any>('/api/selection/'+id)
    if(draft.value.id!==id)return
    if(data.revision!==draft.value.revision){drawer.value=false;await load(page.value);return}
    draft.value.imageStage=data.imageStage;draft.value.imageFolder=data.imageFolder
    folder.value=data.imageFolder||''
    await load(page.value)
  }catch(e){ElMessage.error((e as Error).message)}
}
async function markImages(){
  if(busy.value)return
  busy.value=true
  try{
    const d=draft.value
    await api('/api/selection/flow/images/'+d.id,{method:'POST',body:JSON.stringify({revision:d.revision,stage:d.imageStage==='PENDING'?'COLLECTED':'PROCESSED',folder:folder.value})})
    await refreshFlow()
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function specPayload({suffix,units,lengthCm,widthCm,heightCm,weightKg}:any){return {suffix,units,lengthCm,widthCm,heightCm,weightKg}}
const mobileUrl=location.origin+'/mobile/selection',qrOpen=ref(false),qr=ref<HTMLCanvasElement>()
const mobileResult=ref('')
async function showQr(){
  qrOpen.value=true
}
async function drawQr(){
  await nextTick()
  const {QRCodeWriter,BarcodeFormat}=await import('@zxing/library')
  const matrix=new QRCodeWriter().encode(mobileUrl,BarcodeFormat.QR_CODE,240,240,new Map())
  if(!qr.value)return
  qr.value.width=qr.value.height=240
  const ctx=qr.value.getContext('2d')!
  ctx.fillStyle='white';ctx.fillRect(0,0,240,240);ctx.fillStyle='black'
  for(let y=0;y<240;y++)for(let x=0;x<240;x++)if(matrix.get(x,y))ctx.fillRect(x,y,1,1)
}
async function startMobile(){
  mobileResult.value=''
  try{
    const data=await api<any>('/api/selection/mobile-options')
    await loadRules()
    categories.value=data.categories
    draft.value={...data,code:'手机录入',ruleId:defaultId.value,packaging:0,overrides:[],url:'',status:'DRAFT',revision:0,packing:{},specs:[],shops:data.options?[]:undefined}
    fillPricing()
    templateId.value=undefined;templates.value=[]
    drawer.value=true
  }catch(e){mobileResult.value=(e as Error).message}
}
onMounted(()=>{if(props.mobileEntry)void startMobile();else search()})
function locate(code:string){importing.value=false;q.value=code;status.value='';search()}
const kinds=[{key:'REFERENCE',label:'采购参考图'},{key:'FINAL',label:'处理后成图'}]
const preview=ref<any>()
const writable=computed(()=>edit.value&&draft.value.status==='DRAFT')
const sort=ref('desc'),unsaved=ref(false)
let initial='',pending:any
function changeSort({order}:{order:string}){sort.value=order==='ascending'?'asc':'desc';search()}
function removeSpec(i:number){
  const [removed]=draft.value.specs.splice(i,1)
  draft.value.overrides=draft.value.overrides.filter((x:any)=>x.suffix!==removed.suffix)
}
function addSpec(){
  let n=1
  while(draft.value.specs.some((x:any)=>x.suffix?.toLowerCase()===(n===1?'1roll':n+'rolls')))n++
  draft.value.specs.push({suffix:n===1?'1Roll':n+'Rolls',units:n,profit:ruleForDraft()?.targetProfit})
}
function guard(next?:any){
  if(!drawer.value||!writable.value||initial===JSON.stringify(draft.value))return false
  pending=next
  unsaved.value=true
  return true
}
function closeEditor(){if(!guard())drawer.value=false}
async function resumeEdit(action:string){
  unsaved.value=false
  await save(action)
  if(!drawer.value&&pending)await open(pending)
}
async function removeDraft(row:any){
  try{
    await ElMessageBox.confirm('永久删除 '+row.code+' 及其规格、审核记录和关联？图片库原图保留。此操作无法撤销。','彻底删除草稿',{type:'warning',confirmButtonText:'永久删除'})
    busy.value=true
    await api('/api/selection/'+row.id+'/delete-draft?revision='+row.revision,{method:'POST'})
    if(draft.value.id===row.id)drawer.value=false
    await load(page.value)
  }catch(e){if(e instanceof Error)ElMessage.error(e.message)}finally{busy.value=false}
}
const measures=[{key:'lengthCm',label:'长（cm）'},{key:'widthCm',label:'宽（cm）'},{key:'heightCm',label:'高（cm）'}]
function multiply(units:number,factor:number){
  if(units>=1e14||!Number.isFinite(units))return '—'
  const raw=(BigInt(units.toFixed(4).replace('.',''))*BigInt(Number(factor).toFixed(3).replace('.',''))).toString().padStart(8,'0')
  return (raw.slice(0,-7)+'.'+raw.slice(-7)).replace(/0+$/,'').replace(/\.$/,'')
}
const templates=ref<any[]>([]),templateId=ref<number>()
let templateSeq=0
async function loadTemplates(){
  const seq=++templateSeq
  templates.value=[]
  templateId.value=undefined
  if(!writable.value||!draft.value.categoryId)return
  try{
    const data=await api<any[]>('/api/selection/templates?categoryId='+draft.value.categoryId)
    if(seq===templateSeq)templates.value=data
  }catch(e){if(seq===templateSeq)ElMessage.error((e as Error).message)}
}
async function bindPrice(){
  const id=templateId.value
  const t=templates.value.find((x:any)=>x.id===id)
  if(!id||!t||!draft.value.ruleId||busy.value)return
  try{
    await ElMessageBox.confirm('更新「'+t.data.name+'」的利润与折扣？不更改已保存的选品和各店铺手动改价。','确认模板绑定')
    busy.value=true
    await api('/api/selection/templates/'+id+'/bind-price',{method:'POST',body:JSON.stringify(pricingFields())})
    await loadTemplates()
    templateId.value=id
    ElMessage.success('已绑定，后续套用该规格模板时自动带出定价')
  }catch(e){if(e instanceof Error)ElMessage.error(e.message)}finally{busy.value=false}
}
async function templateAction(action:'apply'|'create'|'archive'){
  if(busy.value||!writable.value)return
  const t=templates.value.find(x=>x.id===templateId.value)
  if(!t&&action!=='create')return
  busy.value=true
  try{
    const d=draft.value
    if(action==='create'){
      const {value}=await ElMessageBox.prompt('保存采购规格、包装、销售规格、各规格利润和折扣。单独改价、图片及店铺不保存。','保存品类模板',{inputPattern:/^.{1,60}$/,inputErrorMessage:'名称为 1 至 60 字'})
      const body=JSON.stringify({name:value,specification:d.specification,packing:d.packing,specs:d.specs.map(specPayload),...pricingFields()})
      const id=await api<number>('/api/selection/templates?categoryId='+d.categoryId,{method:'POST',body})
      await loadTemplates()
      templateId.value=id
      ElMessage.success('已保存模板，当前草稿仍需单独保存')
    }else if(action==='archive'){
      await ElMessageBox.confirm('停用「'+t.data.name+'」？已保存的选品不受影响。','停用模板')
      await api('/api/selection/templates/'+t.id+'/archive',{method:'POST'})
      await loadTemplates()
    }else{
      await ElMessageBox.confirm('套用「'+t.data.name+'」将替换当前采购规格、包装参数和销售规格及绑定的定价模板。将重置手动改价，请核对后保存。','套用模板')
      const {specification,packing,specs}=JSON.parse(JSON.stringify(t.data))
      Object.assign(d,{specification,packing,specs,ruleId:t.data.ruleId??defaultId.value,packaging:0,overrides:[]})
      fillPricing(t.data)
    }
  }catch(e){if(e!=='cancel'&&e!=='close')ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function cost(price:number,units:number){
  if(price==null||!units||!Number.isFinite(Number(price))||price>=1e12||units>=1e14)return '—'
  const scale=(x:number)=>BigInt(Number(x).toFixed(4).replace('.',''))
  const raw=((scale(price)*scale(units)+5000n)/10000n).toString().padStart(5,'0')
  return raw.slice(0,-4)+'.'+raw.slice(-4).replace(/0{1,2}$/,'').padEnd(2,'0')
}
async function open(row:any){
  if(busy.value||(drawer.value&&row.id===draft.value.id)||guard(row))return
  busy.value=true
  try{
    const detail=await api<any>('/api/selection/'+row.id)
    if(detail.revision!==row.revision){await load(page.value);return ElMessage.warning('资料已更新，请重新打开')}
    linkExisting.value=false;keyword.value="";selected.value=null;matches.value=[]
    await loadRules()
    draft.value={...row,...detail,packing:detail.packing||{},ruleId:defaultId.value,...detail.snapshot?.plan,overrides:detail.snapshot?.plan?.overrides||[],packaging:0}
    if(writable.value)fillPricing(detail.snapshot?.plan)
    folder.value=detail.imageFolder||''

    initial=JSON.stringify(draft.value)
    void loadTemplates()
    review.value={reason:'',unit:detail.packing?.unit||'',warehouseId:detail.warehouses?.length===1?detail.warehouses[0].id:null,
      shops:(detail.options||[]).filter((s:any)=>detail.shops.includes(s.id)).map((s:any)=>({...s,fixed:!!s.prefix}))}
    drawer.value=true
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
function link(asset:any,purpose:string){
  if(asset.status!=='ACTIVE')throw Error('图片不可用')
  if(draft.value.photos.some((x:any)=>x.id===asset.id&&x.purpose===purpose))throw Error('同组已关联该图片')
  draft.value.photos.push({...asset,purpose})
}
async function upload(e:Event,purpose:string){
  const input=e.target as HTMLInputElement
  const files=Array.from(input.files||[])
  input.value=''
  await uploadFiles(files,purpose)
}
function paste(event:ClipboardEvent,purpose:string){
  const files=Array.from(event.clipboardData?.files||[]).filter(file=>file.type.startsWith('image/'))
  event.preventDefault()
  if(!files.length)return ElMessage.warning('请先复制图片或截图，图片网址无法直接粘贴')
  void uploadFiles(files,purpose)
}
async function uploadFiles(files:File[],purpose:string){
  if(!files.length||busy.value||!writable.value||!props.user?.permissions.includes('button.images.manage'))return
  if(files.some(file=>!['image/jpeg','image/png','image/gif'].includes(file.type)))return ElMessage.warning('请使用 JPEG、PNG 或 GIF 图片')
  if(files.length+draft.value.photos.length>20)return ElMessage.warning('每款最多 20 张')
  busy.value=true
  try{
    for(const file of files){
      const body=new FormData()
      body.append('file',file)
      link(await api('/api/images/uploads',{method:'POST',body}),purpose)
    }
    ElMessage.success('图片已进库，请保存选品资料')
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
async function attach(purpose:string){
  if(draft.value.photos.length>=20)return ElMessage.warning('每款最多 20 张')
  let id=''
  try{id=(await ElMessageBox.prompt('请输入图片库资产 ID','关联图片',{inputPattern:/^[1-9][0-9]*$/})).value}catch{return}
  busy.value=true
  try{link(await api('/api/images/'+id),purpose)}
  catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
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
watch(()=>JSON.stringify([drawer.value,draft.value.id,draft.value.price,draft.value.specs?.map((s:any)=>[s.suffix,s.units,s.profit]),draft.value.factor,draft.value.shops,draft.value.ruleId,draft.value.packaging]),(_,__,cleanup)=>{
  const d=draft.value
  supplies.value=[];quotes.value=[];estimateError.value='';estimating.value=false
  if(!drawer.value||!writable.value||!d.ruleId||d.price==null||!d.specs?.length)return
  estimating.value=true
  let active=true
  const timer=setTimeout(async()=>{
    try{
      const value=await api<any>('/api/selection/flow/estimate',{method:'POST',body:JSON.stringify({price:d.price,specs:d.specs.map(specPayload),shops:d.shops,plan:pricingFields()})})
      if(active){quotes.value=value.lines;supplies.value=value.supply||[]}
    }catch(e){if(active)estimateError.value=(e as Error).message}finally{if(active)estimating.value=false}
  },220)
  cleanup(()=>{active=false;clearTimeout(timer)})
})
async function save(action:string){
  if(busy.value)return
  busy.value=true
  try{
    const {id,revision,title,englishTitle,categoryId,specification,price,notes}=draft.value
    const specs=draft.value.specs.map(specPayload)
    const shops=draft.value.shops
    const photos=draft.value.photos?.map((x:any)=>({id:x.id,purpose:x.purpose}))
    const plan=draft.value.ruleId?{...pricingFields(),overrides:(draft.value.overrides||[]).filter((x:any)=>(x.shopId===0||shops?.includes(x.shopId))&&specs.some((s:any)=>s.suffix===x.suffix))}:null
    if(action==='SUBMIT'&&(!shops?.length||!plan||estimateError.value||!prices.value.length||estimating.value))return ElMessage.warning('请核对规格供货价并选择上架店铺')
    const body=JSON.stringify({plan,revision,title,englishTitle,categoryId,specification,price,notes,action,specs,shops,photos,packing:draft.value.packing})
    if(props.mobileEntry){
      const result=await api<any>('/api/selection/mobile',{method:'POST',body:JSON.stringify({url:draft.value.url,draft:JSON.parse(body)})})
      mobileResult.value=result.code+(action==='SUBMIT'?' 已提交图片采集':' 草稿已保存')+'，可在电脑选品中心查阅。'
      drawer.value=false
      return
    }
    await api('/api/selection/'+id,{method:'POST',body})
    drawer.value=false
    ElMessage.success(action==='SUBMIT'?'已提交图片采集':action==='SAVE'?'草稿已保存':'已撤回')
    await load(page.value)
  }catch(e){ElMessage.error((e as Error).message)}finally{busy.value=false}
}
</script>
<style scoped>
.flow{padding:14px;margin:14px 0;background:#f1f6fc;border-radius:10px;overflow-wrap:anywhere;font-size:14px}
.flow h3{margin-top:0}
.price-row{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;border-top:1px solid #cddbea;padding:10px 0}
.price-row .el-input-number{width:120px}
.dimensions{grid-column:1/-1;display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;border-bottom:1px solid #dae3ee}
.phone-selection .editor{max-height:none;overflow:visible;padding:12px;border:0;border-radius:12px}
.phone-selection .variants{grid-template-columns:repeat(2,minmax(0,1fr))}
.phone-selection .edit-actions{bottom:56px;justify-content:center}
.phone-selection .template-bar{padding:8px}
.phone-selection .photo-grid{grid-template-columns:minmax(0,1fr)}
.phone-selection .review-grid{grid-template-columns:1fr}
.workspace.split{display:grid;grid-template-columns:minmax(280px,1fr) minmax(0,1.45fr);gap:16px}
.editor{padding:0 16px;background:white;border-left:1px solid #dce4ef;max-height:calc(100vh - 215px);overflow:auto}
.edit-actions{position:sticky;bottom:0;background:white;z-index:5;padding:12px 0;border-top:1px solid #ddd;display:flex;flex-wrap:wrap;gap:6px;justify-content:flex-end}
.workspace .el-pagination{overflow:auto;justify-content:flex-start}
@media(max-width:900px){.workspace.split{display:block}.split>div:first-child{max-height:27vh;overflow:auto}.editor{max-height:58vh}.editor .variants{grid-template-columns:1fr 1fr}}
a{color:var(--el-color-primary);text-decoration:none;font-size:13px}
.en{color:var(--el-text-color-secondary);font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.el-pagination{margin-top:16px;justify-content:flex-end}
.template-bar{display:flex;gap:10px;flex-wrap:wrap;align-items:center;padding:14px;background:#f2f6fa;border-radius:8px;margin-bottom:18px}
.variants>*{min-width:0}.variants>.el-button{align-self:center}.variants :deep(.el-input__wrapper){padding:0 5px}.phone-selection .dimensions{grid-template-columns:1fr 1fr}@media(max-width:900px){.dimensions{grid-template-columns:1fr 1fr}}
.variants{display:grid;grid-template-columns:1fr 1fr 1fr 1fr .85fr 1.2fr auto;gap:6px;align-items:start}
.paste-zone{width:100%;padding:16px 6px;background:white;border:1px dashed #91a6bc;border-radius:6px;cursor:pointer;color:#465d73}
.paste-zone:focus{outline:2px solid var(--el-color-primary);background:var(--el-color-primary-light-9)}
.review-grid{display:grid;gap:0 14px;grid-template-columns:repeat(auto-fit,minmax(185px,1fr))}
details{margin:16px 0;overflow-wrap:anywhere}
.hint{font-size:13px;color:var(--el-text-color-secondary)}
.photo-grid{display:grid;grid-template-columns:1fr 1fr;gap:16px}
.photo-grid section{padding:14px;background:#f5f7fa;border-radius:10px}
.photo-tools{display:flex;gap:14px;margin:12px 0;flex-wrap:wrap}
.upload{cursor:pointer;color:var(--el-color-primary);font-size:14px}
.tile{display:inline-block;width:145px;margin:8px 6px 4px 0;font-size:13px}
.picture{display:block;border:0;background:white;width:100%;height:135px;padding:3px;cursor:zoom-in}
@media(max-width:620px){.variants{grid-template-columns:1fr 1fr}.photo-grid{grid-template-columns:1fr}}
</style>
