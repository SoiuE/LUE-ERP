package com.lue.erp.masterdata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@RestController
public class WarehouseGoodsController {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final AuthService auth;
    private final ObjectMapper json;

    public WarehouseGoodsController(JdbcTemplate db, AuthService auth, ObjectMapper json) {
        this.db = db; this.auth = auth; this.json = json;
    }

    @GetMapping("/api/skus/{skuId}/cost-preview")
    @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> costPreview(@PathVariable long skuId,
            @RequestParam(required=false) Long warehouseId,@AuthenticationPrincipal AuthUser user){
        viewCompositions(user);
        auth.requirePermission(user.id(),"sku.cost.preview");
        requireSku(skuId);
        var warehouses=db.queryForList("SELECT id,warehouse_name name FROM warehouses WHERE status='ACTIVE' ORDER BY is_default DESC,id");
        if(warehouses.isEmpty())throw new IllegalArgumentException("没有启用的仓库");
        long wh=warehouseId==null?((Number)warehouses.get(0).get("id")).longValue():warehouseId;
        if(warehouses.stream().noneMatch(x->((Number)x.get("id")).longValue()==wh))
            throw new IllegalArgumentException("请选择启用仓库");
        var rows=new ArrayList<Map<String,Object>>();
        var warnings=new ArrayList<String>();
        var codes=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        LocalDate today=LocalDate.now(BUSINESS_ZONE);
        var versions=db.queryForList("""
            SELECT id FROM sku_composition_versions WHERE sku_id=? AND status='ACTIVE'
            AND (effective_from IS NULL OR effective_from<=?) AND (effective_to IS NULL OR effective_to>=?)
            """,Long.class,skuId,today,today);
        if(versions.size()>1)throw new IllegalArgumentException("存在多个生效的组成版本，请先处理");
        if(!versions.isEmpty()){
            rows.addAll(db.queryForList("""
                SELECT 'GOODS' kind,g.goods_code code,g.goods_name name,g.barcode,g.unit,i.quantity qty,
                    IF(c.quantity>0 AND c.cost_status='ACTUAL',c.average_unit_cost,g.reference_purchase_price) price,
                    IF(c.quantity>0 AND c.cost_status='ACTUAL','仓库均价','参考采购价') priceSource,
                    IF(g.status='ACTIVE' AND g.is_deleted=FALSE,1,0) enabled
                FROM sku_composition_items i JOIN warehouse_goods g ON g.id=i.warehouse_goods_id
                LEFT JOIN warehouse_goods_costs c ON c.warehouse_goods_id=g.id AND c.warehouse_id=?
                WHERE i.version_id=? AND i.substitute_for_item_id IS NULL ORDER BY i.id
                """,wh,versions.get(0)));
        }
        for(var row:rows){
            codes.add(row.get("code").toString());
            if(row.get("barcode")!=null)codes.add(row.get("barcode").toString());
            if(((Number)row.get("enabled")).intValue()==0)throw new IllegalArgumentException("组成货品已停用："+row.get("code"));
        }
        boolean complete=!rows.isEmpty();
        if(!complete)warnings.add("没有生效的主要货品组成，仅展示包材成本");
        int goodsCount=rows.size();
        var plans=db.queryForMap("SELECT default_product_packaging_plan,default_shipping_material_plan FROM skus WHERE id=?",skuId);
        for(String field:List.of("default_product_packaging_plan","default_shipping_material_plan")){
            String raw=Objects.toString(plans.get(field),"");
            if(raw.isBlank())continue;
            String category=field.equals("default_product_packaging_plan")?"PRODUCT_PACKAGING":"SHIPPING_MATERIAL";
            try{
                var plan=json.readTree(raw);
                if(!plan.isArray())throw new IllegalArgumentException("包材方案格式无效");
                for(var item:plan){
                    String code=item.path("materialCode").asText();
                    if(!codes.add(code))throw new IllegalArgumentException("货品与包材或包材之间重复："+code);
                    var materials=db.queryForList("""
                        SELECT m.category kind,m.material_code code,m.material_name name,m.unit,
                          IF(c.located_qty>0,c.average_unit_cost,m.unit_price) price,
                          IF(c.located_qty>0,'仓库均价','包材档案价') priceSource
                        FROM package_materials m LEFT JOIN package_location_costs c ON c.material_id=m.id AND c.warehouse_id=?
                        WHERE m.material_code=? AND m.category=? AND m.status='ACTIVE' AND m.is_deleted=FALSE
                        """,wh,code,category);
                    if(materials.isEmpty())throw new IllegalArgumentException("包材已停用、分类变化或不存在："+code);
                    var material=materials.get(0);
                    material.put("qty",item.hasNonNull("quantity")?positive(item.get("quantity").asText(),"包材用量"):BigDecimal.ONE);
                    rows.add(material);
                }
            }catch(java.io.IOException e){throw new IllegalArgumentException("包材方案格式无效",e);}
        }
        if(rows.size()==goodsCount)warnings.add("未配置包材，包材按零计算");
        BigDecimal goodsCost=BigDecimal.ZERO,packageCost=BigDecimal.ZERO;
        for(var row:rows){
            BigDecimal price=new BigDecimal(Objects.toString(row.get("price"),"0"));
            if(price.signum()==0)warnings.add(row.get("code")+" 单价为零，请核实");
            BigDecimal amount=price.multiply((BigDecimal)row.get("qty")).setScale(4,java.math.RoundingMode.HALF_UP);
            row.put("amount",amount);
            if("GOODS".equals(row.get("kind")))goodsCost=goodsCost.add(amount);
            else packageCost=packageCost.add(amount);
        }
        return ApiResponse.ok(Map.of("warehouses",warehouses,"warehouseId",wh,"items",rows,"warnings",warnings,
                "goodsCost",goodsCost,"packageCost",packageCost,"total",goodsCost.add(packageCost),"complete",complete));
    }

    public record GoodsOverview(List<Long> ids,Long warehouseId){}
    @PostMapping("/api/warehouse-goods/overview") @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> overview(@RequestBody GoodsOverview input,@AuthenticationPrincipal AuthUser user){
        viewGoods(user);
        var ids=input.ids();
        if(ids==null||ids.isEmpty()||ids.size()>100||ids.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("请选择本页货品");
        var result=new HashMap<String,Object>();
        if(auth.hasPermission(user.id(),"warehouse.location_stock.view")){
            var warehouses=db.queryForList("SELECT id,warehouse_name name FROM warehouses WHERE status='ACTIVE' ORDER BY is_default DESC,id");
            result.put("warehouses",warehouses);
            if(!warehouses.isEmpty()){
                long wh=input.warehouseId()==null?((Number)warehouses.get(0).get("id")).longValue():input.warehouseId();
                if(warehouses.stream().noneMatch(x->((Number)x.get("id")).longValue()==wh))throw new IllegalArgumentException("请选择启用仓库");
                result.put("warehouseId",wh);
                var params=new ArrayList<Object>();params.add(wh);params.addAll(ids);
                result.put("stock",db.queryForList("""
                    SELECT b.warehouse_goods_id goodsId,SUM(b.available_qty-COALESCE(op.held,0)) qty
                    FROM warehouse_goods_location_balances b
                    JOIN warehouse_location_policy l ON l.id=b.location_id AND l.bin_use='GOODS' AND l.status='ACTIVE' AND l.zone_code IN ('RC','BH')
                    LEFT JOIN open_goods_picks op ON op.warehouse_id=b.warehouse_id AND op.warehouse_goods_id=b.warehouse_goods_id AND op.location_id=b.location_id
                    WHERE b.warehouse_id=? AND b.warehouse_goods_id IN (
                    """+SkuCompositionSummary.marks(ids.size())+") GROUP BY b.warehouse_goods_id",params.toArray()));
            }
        }
        if(auth.hasPermission(user.id(),"master.skus.view")&&auth.hasPermission(user.id(),"master.compositions.view"))
            result.put("children",SkuCompositionSummary.children(db,ids,auth.hasPermission(user.id(),"master.mappings.view")));
        return ApiResponse.ok(result);
    }

    @GetMapping("/api/skus/{skuId}/product-details")
    public ApiResponse<Map<String,Object>> productDetails(@PathVariable long skuId,@AuthenticationPrincipal AuthUser u) {
        auth.requirePermission(u.id(),"master.skus.view"); requireSku(skuId);
        Map<String,Object> result=db.queryForMap("SELECT id,internal_sku internalSku,product_name productName,length,width,height,weight weightKg,supply_price supplyPrice,specification,barcode,status,note FROM skus WHERE id=? AND is_deleted=FALSE",skuId);
        if(auth.hasPermission(u.id(),"master.compositions.view")&&auth.hasPermission(u.id(),"master.goods.view"))
            SkuCompositionSummary.enrich(db,List.of(result));
        if(auth.hasPermission(u.id(),"master.mappings.view"))result.put("mappings",db.queryForList("SELECT m.id,m.sku_id skuId,m.shop_id shopId,s.shop_name shopName,s.shop_identifier shopIdentifier,m.platform_sku platformSku,m.platform_product_id platformProductId,m.platform_product_name platformProductName,(SELECT price FROM selection_listing_prices q WHERE q.shop_id=m.shop_id AND q.sku_id=m.sku_id AND q.platform_sku=m.platform_sku) listingPrice,m.status FROM shop_sku_mappings m JOIN shops s ON s.id=m.shop_id WHERE m.sku_id=? AND m.is_deleted=FALSE ORDER BY m.id DESC",skuId));
        return ApiResponse.ok(result);
    }

    @GetMapping("/api/warehouse-goods/categories")
    public ApiResponse<Map<String,Object>> categories(@AuthenticationPrincipal AuthUser user) {
        viewGoods(user);
        return ApiResponse.ok(Map.of("items",db.queryForList("""
            SELECT c.id,c.code,c.name,c.enabled,c.next_number nextNumber,
              (SELECT COUNT(*) FROM goods_code_issues i WHERE i.category_id=c.id) issued
            FROM goods_categories c ORDER BY c.code
            """)));
    }

    @PostMapping("/api/warehouse-goods/categories") @Transactional
    public ApiResponse<Map<String,Object>> category(@RequestBody Map<String,Object> body,
            @AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manageGoods(user);
        String name=required(body,"name");
        maxLength(name,80,"品类名称");
        long id;
        if(body.get("id")==null) {
            String code=required(body,"code").toUpperCase(Locale.ROOT);
            if(!code.matches("[A-Z][A-Z0-9]{0,15}")) throw new IllegalArgumentException("品类代码须为字母开头的 1 到 16 位英文或数字");
            db.update("INSERT INTO goods_categories(code,name) VALUES (?,?)",code,name);
            id=lastId();
        } else {
            id=number(body.get("id"),"品类");
            if(!(body.get("enabled") instanceof Boolean enabled)) throw new IllegalArgumentException("缺少品类启用状态");
            if(db.queryForList("SELECT id FROM goods_categories WHERE id=? FOR UPDATE",id).isEmpty())
                throw new IllegalArgumentException("品类不存在");
            db.update("UPDATE goods_categories SET name=?,enabled=? WHERE id=?",name,enabled,id);
        }
        audit(user,req,"goods_category.save","goods_category",id,body);
        return ApiResponse.ok(Map.of("id",id));
    }

    @GetMapping("/api/warehouse-goods/code-preview")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ApiResponse<Map<String,Object>> codePreview(@RequestParam long categoryId,@RequestParam List<Long> ids,
            @AuthenticationPrincipal AuthUser user){
        manageGoods(user);
        if(ids.isEmpty() || ids.size()>100 || new HashSet<>(ids).size()!=ids.size() || ids.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("请选择 1 至 100 个不同的历史货品");
        var categories=db.queryForList("SELECT code,next_number FROM goods_categories WHERE id=? AND enabled=TRUE",categoryId);
        if(categories.isEmpty()) throw new IllegalArgumentException("请选择启用品类");
        var category=categories.get(0);
        long next=((Number)category.get("next_number")).longValue();
        var rows=db.queryForList("""
            SELECT g.id,g.goods_code oldCode,g.goods_name goodsName,g.status
            FROM warehouse_goods g LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            WHERE i.goods_id IS NULL AND g.is_deleted=FALSE AND g.id IN (
            """+String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY g.id",ids.toArray());
        if(rows.size()!=ids.size()) throw new IllegalArgumentException("包含已发号或不存在的货品，请刷新");
        for(var row:rows){
            String candidate;
            do {
                candidate=category.get("code")+"-"+String.format(Locale.ROOT,"%04d",next);
                next=Math.incrementExact(next);
            } while(!db.queryForList("SELECT id FROM warehouse_goods WHERE goods_code=?",candidate).isEmpty());
            row.put("proposed",candidate);
        }
        return ApiResponse.ok(Map.of("items",rows));
    }

    private record Issue(long category,long serial,String code,String key) {}

    private Issue allocate(long category,String key) {
        if(!key.matches("[A-Za-z0-9-]{16,64}")) throw new IllegalArgumentException("请刷新后重新申请编号");
        var categories=db.queryForList("SELECT code,next_number FROM goods_categories WHERE id=? AND enabled=TRUE FOR UPDATE",category);
        if(categories.isEmpty()) throw new IllegalArgumentException("请选择有效品类");
        var row=categories.get(0);
        String prefix=row.get("code")+"-";
        long serial=((Number)row.get("next_number")).longValue();
        String code;
        do {
            code=prefix+String.format(Locale.ROOT,"%04d",serial);
            serial=Math.incrementExact(serial);
        } while(!db.queryForList("SELECT id FROM warehouse_goods WHERE goods_code=? FOR UPDATE",code).isEmpty());
        db.update("UPDATE goods_categories SET next_number=? WHERE id=?",serial,category);
        return new Issue(category,serial-1,code,key);
    }

    private void checkManualCode(String code){
        if(code.matches("[A-Z][A-Z0-9]{0,15}-[0-9]{4,}(-V[0-9]+)?"))
            throw new IllegalArgumentException("标准货品码由品类自动分配，请勿手填");
    }


    @GetMapping("/api/warehouse-goods")
    public ApiResponse<Map<String,Object>> goods(@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int pageSize, @RequestParam(required=false) String q,
            @RequestParam(required=false) String status, @AuthenticationPrincipal AuthUser user) {
        viewGoods(user);
        int p=Math.max(1,page), s=Math.min(100,Math.max(1,pageSize));
        String where=" WHERE g.is_deleted=FALSE"; List<Object> args=new ArrayList<>();
        if(q!=null&&!q.isBlank()) { where+=" AND (g.goods_code LIKE ? OR g.goods_name LIKE ? OR g.specification LIKE ? OR g.barcode LIKE ?)"; for(int i=0;i<4;i++)args.add("%"+q.trim()+"%"); }
        if(status!=null&&!status.isBlank()){where+=" AND g.status=?";args.add(status);}
        Long total=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods g"+where,Long.class,args.toArray());
        args.add(s);args.add((p-1)*s);
        List<Map<String,Object>> items=db.queryForList("SELECT g.id,g.goods_code goodsCode,c.name categoryName,c.code categoryCode,i.category_id categoryId,i.display_code displayCode,i.generation,g.goods_name goodsName,g.specification,COALESCE(NULLIF(g.barcode,''),g.goods_code) barcode,g.label_printed_at printedAt,g.unit,g.default_supplier_id defaultSupplierId,s.supplier_name supplierName,g.reference_purchase_price referencePurchasePrice,g.status,g.note,g.created_at createdAt,g.updated_at updatedAt FROM warehouse_goods g LEFT JOIN goods_code_issues i ON i.goods_id=g.id LEFT JOIN goods_categories c ON c.id=i.category_id LEFT JOIN suppliers s ON s.id=g.default_supplier_id"+where+" ORDER BY g.goods_code LIMIT ? OFFSET ?",args.toArray());
        return ApiResponse.ok(Map.of("items",items,"total",Objects.requireNonNullElse(total,0L),"page",p,"pageSize",s));
    }

    public record PrintedLabel(long id,String goodsCode,String barcode){}
    @PostMapping("/api/warehouse-goods/confirm-labels") @Transactional
    public ApiResponse<Integer> confirmLabels(@RequestBody List<PrintedLabel> labels,@AuthenticationPrincipal AuthUser user){
        manageGoods(user);
        if(labels.isEmpty()||labels.size()>1000)throw new IllegalArgumentException("每批限 1 至 1000 个货品");
        for(var row:labels.stream().sorted(Comparator.comparingLong(PrintedLabel::id)).toList()){
            var current=db.queryForList("SELECT goods_code,COALESCE(NULLIF(barcode,''),goods_code) barcode FROM warehouse_goods WHERE id=? AND is_deleted=FALSE FOR UPDATE",row.id());
            if(current.isEmpty()||!row.goodsCode().equals(current.get(0).get("goods_code"))||!row.barcode().equals(current.get(0).get("barcode")))
                throw new IllegalArgumentException("货品或条码已变化，请刷新后重新打印");
            db.update("UPDATE warehouse_goods SET label_printed_at=CURRENT_TIMESTAMP WHERE id=?",row.id());
        }
        return ApiResponse.ok(labels.size());
    }

    @GetMapping("/api/warehouse-goods/lookups")
    public ApiResponse<Map<String,Object>> lookups(@AuthenticationPrincipal AuthUser user) {
        viewGoods(user);
        return ApiResponse.ok(Map.of("suppliers",db.queryForList("SELECT id,supplier_code supplierCode,supplier_name supplierName FROM suppliers WHERE status='ACTIVE' AND is_deleted=FALSE ORDER BY supplier_name")));
    }

    @PostMapping("/api/warehouse-goods") @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> createGoods(@RequestBody Map<String,Object> b,@AuthenticationPrincipal AuthUser u,HttpServletRequest req) {
        manageGoods(u);
        Issue issue=null;
        if(b.get("categoryId")!=null) {
            long category=number(b.get("categoryId"),"品类");
            String key=required(b,"requestKey");
            var locked=db.queryForList("SELECT id FROM goods_categories WHERE id=? FOR UPDATE",category);
            if(locked.isEmpty()) throw new IllegalArgumentException("品类不存在");
            var prior=db.queryForList("""
                SELECT i.goods_id id,i.category_id categoryId,g.goods_code goodsCode,g.goods_name goodsName
                FROM goods_code_issues i JOIN warehouse_goods g ON g.id=i.goods_id WHERE i.request_key=? FOR UPDATE
                """,key);
            if(!prior.isEmpty()){
                var old=prior.get(0);
                if(((Number)old.get("categoryId")).longValue()!=category || !required(b,"goodsName").equals(old.get("goodsName")))
                    throw new IllegalArgumentException("本次请求已关联其他货品，请重新打开新增窗口");
                return ApiResponse.ok(old);
            }
            issue=allocate(category,key);
            b=new HashMap<>(b);
            b.put("goodsCode",issue.code());
        } else checkManualCode(required(b,"goodsCode").toUpperCase(Locale.ROOT));
        validateGoods(b); String code=required(b,"goodsCode").toUpperCase(Locale.ROOT),name=required(b,"goodsName"),unit=required(b,"unit");
        BigDecimal price=nonNegative(b.getOrDefault("referencePurchasePrice",BigDecimal.ZERO),"参考采购价");
        Long supplier=optionalLong(b.get("defaultSupplierId")); if(supplier!=null) requireSupplier(supplier);
        String spec=text(b.get("specification")),barcode=text(b.get("barcode")),note=text(b.get("note")); String status=status(b.get("status"));
        db.update("INSERT INTO warehouse_goods(goods_code,goods_name,specification,barcode,unit,default_supplier_id,reference_purchase_price,status,note,created_by) VALUES (?,?,?,?,?,?,?,?,?,?)",code,name,spec,barcode==null||barcode.isBlank()?code:barcode,unit,supplier,price,status,note,u.id());
        long id=lastId();
        if(issue!=null) db.update("""
            INSERT INTO goods_code_issues(goods_id,category_id,serial_no,display_code,request_key)
            VALUES (?,?,?,?,?)
            """,id,issue.category(),issue.serial(),code,issue.key());
        audit(u,req,"warehouse_goods.create","warehouse_goods",id,b);
        return ApiResponse.ok(Map.of("id",id,"goodsCode",code));
    }

    @PutMapping("/api/warehouse-goods/{id}") @Transactional
    public ApiResponse<Map<String,Boolean>> updateGoods(@PathVariable long id,@RequestBody Map<String,Object> b,@AuthenticationPrincipal AuthUser u,HttpServletRequest req) {
        manageGoods(u); validateGoods(b); existsGoods(id); Map<String,Object> before=db.queryForMap("SELECT goods_code goodsCode,goods_name goodsName,specification,barcode,unit,default_supplier_id defaultSupplierId,reference_purchase_price referencePurchasePrice,status,note FROM warehouse_goods WHERE id=? FOR UPDATE",id);
        String code=required(b,"goodsCode").toUpperCase(Locale.ROOT),name=required(b,"goodsName"),unit=required(b,"unit");
        if(!code.equals(before.get("goodsCode"))){
            if(!db.queryForList("SELECT goods_id FROM goods_code_issues WHERE goods_id=?",id).isEmpty())
                throw new IllegalArgumentException("已发放的货品编码不可变更");
            checkManualCode(code);
        }
        if(!unit.equals(before.get("unit"))&&!db.queryForList("SELECT id FROM sku_composition_items WHERE warehouse_goods_id=? LIMIT 1 FOR SHARE",id).isEmpty())throw new IllegalArgumentException("该货品已被组成清单引用，不能修改单位；请新建货品以保留历史用量口径");
        BigDecimal price=nonNegative(b.getOrDefault("referencePurchasePrice",BigDecimal.ZERO),"参考采购价");
        Long supplier=optionalLong(b.get("defaultSupplierId")); if(supplier!=null)requireSupplier(supplier);
        String label=text(b.get("barcode"));
        if(label==null||label.isBlank())label=code;
        db.update("UPDATE warehouse_goods SET label_printed_at=IF(BINARY goods_code=BINARY ? AND BINARY COALESCE(NULLIF(barcode,''),goods_code)=BINARY ?,label_printed_at,NULL),goods_code=?,goods_name=?,specification=?,barcode=?,unit=?,default_supplier_id=?,reference_purchase_price=?,status=?,note=? WHERE id=? AND is_deleted=FALSE",code,label,code,name,text(b.get("specification")),label,unit,supplier,price,status(b.get("status")),text(b.get("note")),id);
        audit(u,req,"warehouse_goods.update","warehouse_goods",id,Map.of("before",before,"after",b)); return ApiResponse.ok(Map.of("updated",true));
    }

    @PostMapping("/api/warehouse-goods/{id}/deactivate") @Transactional
    public ApiResponse<Map<String,Boolean>> deactivateGoods(@PathVariable long id,@AuthenticationPrincipal AuthUser u,HttpServletRequest req) {
        manageGoods(u); existsGoods(id); db.update("UPDATE warehouse_goods SET status='INACTIVE' WHERE id=?",id);
        audit(u,req,"warehouse_goods.deactivate","warehouse_goods",id,Map.of("status","INACTIVE"));return ApiResponse.ok(Map.of("deactivated",true));
    }

    @GetMapping("/api/skus/{skuId}/compositions")
    public ApiResponse<Map<String,Object>> versions(@PathVariable long skuId,@AuthenticationPrincipal AuthUser u) {
        viewCompositions(u); requireSku(skuId);
        List<Map<String,Object>> versions=db.queryForList("SELECT id,sku_id skuId,version_no versionNo,status,effective_from effectiveFrom,effective_to effectiveTo,change_reason changeReason,created_by createdBy,created_at createdAt,deactivation_reason deactivationReason,deactivated_at deactivatedAt,deactivated_by deactivatedBy FROM sku_composition_versions WHERE sku_id=? ORDER BY version_no DESC",skuId);
        for(Map<String,Object> v:versions)v.put("items",compositionItems(((Number)v.get("id")).longValue()));
        return ApiResponse.ok(Map.of("versions",versions));
    }

    @PostMapping("/api/skus/{skuId}/compositions") @Transactional
    public ApiResponse<Map<String,Object>> createVersion(@PathVariable long skuId,@RequestBody Map<String,Object> b,@AuthenticationPrincipal AuthUser u,HttpServletRequest req) {
        manageCompositions(u); requireSku(skuId); String reason=required(b,"changeReason"); maxLength(reason,1000,"修改原因"); LocalDate from=date(b.get("effectiveFrom")),to=date(b.get("effectiveTo"));
        if(from!=null&&to!=null&&to.isBefore(from))throw new IllegalArgumentException("停用日期不能早于生效日期");
        List<Map<String,Object>> rows=maps(b.get("items")); if(rows.isEmpty())throw new IllegalArgumentException("组成清单至少需要一个主要货品");
        Integer primaryCount=0; for(Map<String,Object> row:rows)if(row.get("substituteForIndex")==null)primaryCount++;
        if(primaryCount==0)throw new IllegalArgumentException("组成清单至少需要一个主要货品");
        db.queryForMap("SELECT id FROM skus WHERE id=? FOR UPDATE",skuId);
        validateCompositionRows(rows);
        Integer version=db.queryForObject("SELECT COALESCE(MAX(version_no),0)+1 FROM sku_composition_versions WHERE sku_id=? FOR UPDATE",Integer.class,skuId);
        String state=Objects.toString(b.getOrDefault("status","ACTIVE")); if(!Set.of("ACTIVE","INACTIVE").contains(state))throw new IllegalArgumentException("版本状态无效");
        if("ACTIVE".equals(state))ensureNoOverlap(skuId,from,to);
        db.update("INSERT INTO sku_composition_versions(sku_id,version_no,status,effective_from,effective_to,change_reason,created_by) VALUES (?,?,?,?,?,?,?)",skuId,version,state,from,to,reason,u.id()); long versionId=lastId();
        List<Long> itemIds=new ArrayList<>();
        for(int i=0;i<rows.size();i++) { Map<String,Object> row=rows.get(i); if(row.get("substituteForIndex")!=null)continue; itemIds.add(insertItem(versionId,row,null)); }
        for(int i=0;i<rows.size();i++) { Map<String,Object> row=rows.get(i); if(row.get("substituteForIndex")==null)continue; int parent=index(row.get("substituteForIndex")); if(parent<0||parent>=rows.size()||rows.get(parent).get("substituteForIndex")!=null)throw new IllegalArgumentException("替代货品必须关联有效的主要货品行"); insertItem(versionId,row,itemIds.get(primaryOrdinal(rows,parent))); }
        audit(u,req,"sku_composition.create_version","sku_composition_version",versionId,b);
        return ApiResponse.ok(Map.of("id",versionId,"versionNo",version));
    }

    @PostMapping("/api/skus/{skuId}/compositions/{versionId}/deactivate") @Transactional
    public ApiResponse<Map<String,Boolean>> deactivateVersion(@PathVariable long skuId,@PathVariable long versionId,@RequestBody Map<String,Object> b,@AuthenticationPrincipal AuthUser u,HttpServletRequest req) {
        manageCompositions(u); String reason=required(b,"reason"); maxLength(reason,1000,"停用原因"); LocalDate end=date(b.get("effectiveTo"));
        requireSku(skuId); db.queryForMap("SELECT id FROM skus WHERE id=? FOR UPDATE",skuId);
        Map<String,Object> v=db.queryForMap("SELECT status,effective_from effectiveFrom FROM sku_composition_versions WHERE id=? AND sku_id=? FOR UPDATE",versionId,skuId);
        if("INACTIVE".equals(v.get("status")))throw new IllegalArgumentException("该版本已停用");
        LocalDate from=sqlDate(v.get("effectiveFrom")); if(end!=null&&from!=null&&end.isBefore(from))throw new IllegalArgumentException("停用日期不能早于生效日期");
        db.update("UPDATE sku_composition_versions SET status='INACTIVE',effective_to=COALESCE(?,effective_to),deactivation_reason=?,deactivated_by=?,deactivated_at=CURRENT_TIMESTAMP WHERE id=?",end,reason,u.id(),versionId);
        audit(u,req,"sku_composition.deactivate_version","sku_composition_version",versionId,Map.of("reason",reason,"effectiveTo",Objects.toString(end,"")));
        return ApiResponse.ok(Map.of("deactivated",true));
    }

    @GetMapping("/api/skus/{skuId}/compositions/preview")
    public ApiResponse<Map<String,Object>> preview(@PathVariable long skuId,@RequestParam BigDecimal quantity,@RequestParam(required=false) String date,@RequestParam(required=false) Long versionId,@AuthenticationPrincipal AuthUser u) {
        viewCompositions(u); requireSku(skuId); quantity=positive(quantity,"销售数量");
        LocalDate on=date==null||date.isBlank()?LocalDate.now(BUSINESS_ZONE):date(date);
        List<Map<String,Object>> selected=versionId==null?db.queryForList("SELECT id,version_no versionNo FROM sku_composition_versions WHERE sku_id=? AND status='ACTIVE' AND (effective_from IS NULL OR effective_from<=?) AND (effective_to IS NULL OR effective_to>=?) ORDER BY effective_from DESC,version_no DESC",skuId,on,on):db.queryForList("SELECT id,version_no versionNo FROM sku_composition_versions WHERE sku_id=? AND id=?",skuId,versionId);
        if(selected.isEmpty())throw new IllegalArgumentException("指定日期没有生效的组成清单版本");
        if(selected.size()>1)throw new IllegalStateException("同一日期存在多个生效版本，请先处理版本日期重叠");
        long selectedId=((Number)selected.get(0).get("id")).longValue(); List<Map<String,Object>> all=compositionItems(selectedId),expanded=new ArrayList<>();
        for(Map<String,Object> row:all)if(row.get("substituteForItemId")==null){Map<String,Object>x=new LinkedHashMap<>(row);x.put("requiredQuantity",((BigDecimal)row.get("quantity")).multiply(quantity));List<Map<String,Object>>alternatives=new ArrayList<>();for(Map<String,Object>a:all)if(Objects.equals(a.get("substituteForItemId"),row.get("id"))){Map<String,Object>option=new LinkedHashMap<>(a);option.put("requiredQuantity",((BigDecimal)a.get("quantity")).multiply(quantity));alternatives.add(option);}x.put("alternatives",alternatives);expanded.add(x);}
        return ApiResponse.ok(Map.of("skuId",skuId,"versionId",selectedId,"versionNo",selected.get(0).get("versionNo"),"salesQuantity",quantity,"effectiveDate",on,"items",expanded));
    }

    private List<Map<String,Object>> compositionItems(long versionId){return db.queryForList("SELECT i.id,i.version_id versionId,i.warehouse_goods_id warehouseGoodsId,g.goods_code goodsCode,g.goods_name goodsName,g.specification,g.unit,i.quantity,i.substitute_for_item_id substituteForItemId,i.note FROM sku_composition_items i JOIN warehouse_goods g ON g.id=i.warehouse_goods_id WHERE i.version_id=? ORDER BY i.id",versionId);}
    private void validateCompositionRows(List<Map<String,Object>> rows){
        if(rows.size()>500)throw new IllegalArgumentException("单个组成版本最多 500 行");
        Set<String>unique=new HashSet<>();
        for(Map<String,Object>r:rows){
            long goods=number(r.get("warehouseGoodsId"),"货品"); existsActiveGoods(goods);
            r.put("_quantity",positive(r.get("quantity"),"货品用量")); maxLength(text(r.get("note")),500,"明细说明");
            Integer parent=r.get("substituteForIndex")==null?null:index(r.get("substituteForIndex"));
            if(parent!=null){if(parent<0||parent>=rows.size()||rows.get(parent).get("substituteForIndex")!=null)throw new IllegalArgumentException("替代货品必须关联同一版本的主要货品行");if(goods==number(rows.get(parent).get("warehouseGoodsId"),"主要货品"))throw new IllegalArgumentException("货品不能替代自身");}
            if(!unique.add((parent==null?"PRIMARY":parent.toString())+":"+goods))throw new IllegalArgumentException("主要货品或同一主要货品的替代件不能重复，请合并用量");
        }
    }
    private long insertItem(long version,Map<String,Object>r,Long parent){db.update("INSERT INTO sku_composition_items(version_id,warehouse_goods_id,quantity,substitute_for_item_id,note) VALUES (?,?,?,?,?)",version,number(r.get("warehouseGoodsId"),"货品"),r.get("_quantity"),parent,text(r.get("note")));return lastId();}
    private void ensureNoOverlap(long sku,LocalDate from,LocalDate to){
        LocalDate newStart=from==null?LocalDate.MIN:from,newEnd=to==null?LocalDate.MAX:to;
        List<Map<String,Object>> active=db.queryForList("SELECT effective_from effectiveFrom,effective_to effectiveTo FROM sku_composition_versions WHERE sku_id=? AND status='ACTIVE' FOR UPDATE",sku);
        for(Map<String,Object>row:active){LocalDate oldStart=sqlDate(row.get("effectiveFrom")),oldEnd=sqlDate(row.get("effectiveTo"));if(oldStart==null)oldStart=LocalDate.MIN;if(oldEnd==null)oldEnd=LocalDate.MAX;if(!newStart.isAfter(oldEnd)&&!oldStart.isAfter(newEnd))throw new IllegalArgumentException("该生效区间与现有启用版本重叠");}
    }
    private int primaryOrdinal(List<Map<String,Object>>rows,int sourceIndex){int n=0;for(int i=0;i<sourceIndex;i++)if(rows.get(i).get("substituteForIndex")==null)n++;return n;}
    private void requireSku(long id){Integer n=db.queryForObject("SELECT COUNT(*) FROM skus WHERE id=? AND is_deleted=FALSE",Integer.class,id);if(n==null||n==0)throw new IllegalArgumentException("内部销售 SKU 不存在");}
    private void existsGoods(long id){Integer n=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods WHERE id=? AND is_deleted=FALSE",Integer.class,id);if(n==null||n==0)throw new IllegalArgumentException("仓库货品不存在");}
    private void existsActiveGoods(long id){List<Map<String,Object>> rows=db.queryForList("SELECT id FROM warehouse_goods WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE FOR SHARE",id);if(rows.isEmpty())throw new IllegalArgumentException("组成清单只能引用启用中的仓库货品");}
    private void validateGoods(Map<String,Object>b){maxLength(required(b,"goodsCode"),100,"货品编码");maxLength(required(b,"goodsName"),255,"货品名称");maxLength(required(b,"unit"),32,"单位");maxLength(text(b.get("specification")),255,"规格");maxLength(text(b.get("barcode")),100,"条码");maxLength(text(b.get("note")),1000,"备注");}
    private static void maxLength(String value,int max,String label){if(value!=null&&value.length()>max)throw new IllegalArgumentException(label+"最多 "+max+" 个字符");}
    private void requireSupplier(long id){Integer n=db.queryForObject("SELECT COUNT(*) FROM suppliers WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE",Integer.class,id);if(n==null||n==0)throw new IllegalArgumentException("默认供应商不存在或已停用");}
    private void viewGoods(AuthUser u){auth.requirePermission(u.id(),"master.goods.view");}
    private void manageGoods(AuthUser u){viewGoods(u);auth.requirePermission(u.id(),"button.goods.manage");}
    private void viewCompositions(AuthUser u){auth.requirePermission(u.id(),"master.compositions.view");auth.requirePermission(u.id(),"master.skus.view");}
    private void manageCompositions(AuthUser u){viewCompositions(u);auth.requirePermission(u.id(),"button.compositions.manage");}
    private void audit(AuthUser u,HttpServletRequest req,String action,String type,long id,Object detail){try{db.update("INSERT INTO operation_logs(user_id,username,action,resource_type,resource_id,detail,ip_address,success) VALUES (?,?,?,?,?,CAST(? AS JSON),?,TRUE)",u.id(),u.username(),action,type,String.valueOf(id),json.writeValueAsString(detail),req.getRemoteAddr());}catch(Exception e){throw new IllegalStateException("操作日志写入失败",e);}}
    private long lastId(){return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));}
    private static String required(Map<String,Object>b,String k){String s=text(b.get(k));if(s==null||s.isBlank())throw new IllegalArgumentException(k+" 为必填项");return s;}
    private static String text(Object x){return x==null?null:String.valueOf(x).trim();}
    private static String status(Object x){String s=Objects.toString(x,"ACTIVE");if(!Set.of("ACTIVE","INACTIVE").contains(s))throw new IllegalArgumentException("状态值无效");return s;}
    private static BigDecimal positive(Object x,String label){BigDecimal n=nonNegative(x,label);if(n.signum()==0)throw new IllegalArgumentException(label+"必须大于 0");return n;}
    private static BigDecimal nonNegative(Object x,String label){try{BigDecimal n=new BigDecimal(Objects.toString(x,"0"));BigDecimal normalized=n.stripTrailingZeros();if(n.signum()<0||normalized.precision()>18||normalized.scale()>4||normalized.precision()-normalized.scale()>14)throw new IllegalArgumentException(label+"格式无效");return n;}catch(NumberFormatException e){throw new IllegalArgumentException(label+"必须为有效数字");}}
    private static long number(Object x,String label){try{return Long.parseLong(String.valueOf(x));}catch(Exception e){throw new IllegalArgumentException(label+"无效");}}
    private static int index(Object x){try{return Integer.parseInt(String.valueOf(x));}catch(Exception e){throw new IllegalArgumentException("替代货品行关联无效");}}
    private static Long optionalLong(Object x){return x==null||String.valueOf(x).isBlank()?null:number(x,"供应商");}
    private static LocalDate date(Object x){if(x==null||String.valueOf(x).isBlank())return null;try{return LocalDate.parse(String.valueOf(x));}catch(Exception e){throw new IllegalArgumentException("日期格式应为 YYYY-MM-DD");}}
    private static LocalDate sqlDate(Object x){return x==null?null:x instanceof Date d?d.toLocalDate():LocalDate.parse(String.valueOf(x));}
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> maps(Object x){if(!(x instanceof List<?>l))throw new IllegalArgumentException("组成明细必须为数组");List<Map<String,Object>>rows=new ArrayList<>();for(Object item:l){if(!(item instanceof Map<?,?>))throw new IllegalArgumentException("组成明细格式无效");rows.add(new LinkedHashMap<>((Map<String,Object>)item));}return rows;}
}
