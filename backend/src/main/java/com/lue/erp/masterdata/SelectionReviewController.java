package com.lue.erp.masterdata;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import com.lue.erp.images.ImageAssetService;
import com.lue.erp.warehouse.WarehouseLocationsController;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/selection")
public class SelectionReviewController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final WarehouseGoodsController goods;
    private final SalesSpecController sales;
    private final WarehouseLocationsController locations;
    private final ImageAssetService images;

    public SelectionReviewController(JdbcTemplate db, AuthService auth, WarehouseGoodsController goods,
            SalesSpecController sales, WarehouseLocationsController locations, ImageAssetService images) {
        this.db=db;
        this.auth=auth;
        this.goods=goods;
        this.sales=sales;
        this.locations=locations;
        this.images=images;
    }

    public record Source(long revision,long goodsId,String goodsCode,String unit,String reason) {}

    private void requireSource(AuthUser user){
        for(String permission:List.of("selection.view","selection.approve","master.goods.view","button.goods.manage"))
            auth.requirePermission(user.id(),permission);
    }

    private static final String MATCH="""
        SELECT g.id,g.goods_code goodsCode,g.goods_name goodsName,g.specification,g.unit,
               g.reference_purchase_price price
        FROM warehouse_goods g JOIN goods_code_issues i ON i.goods_id=g.id
        JOIN selection_candidates c ON c.category_id=i.category_id
        WHERE c.id=? AND c.status='READY'
          AND COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.unit')),''),g.unit)=g.unit AND g.status='ACTIVE' AND g.is_deleted=FALSE
          AND NOT EXISTS (SELECT 1 FROM goods_retirements r WHERE r.live_goods=g.id)
        """;

    @GetMapping("/{id}/matches")
    public ApiResponse<List<Map<String,Object>>> matches(@PathVariable long id,@RequestParam String q,
            @AuthenticationPrincipal AuthUser user){
        requireSource(user);
        String key=q.trim();
        if(key.isEmpty()||key.length()>255)throw new IllegalArgumentException("请输入货品编码或名称");
        return ApiResponse.ok(db.queryForList(MATCH+"""
             AND (LOCATE(?,g.goods_code)>0 OR LOCATE(?,g.goods_name)>0)
             ORDER BY (g.goods_code=?) DESC,g.goods_code LIMIT 30
            """,id,key,key,key));
    }

    @PostMapping("/{id}/source")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> source(@PathVariable long id,@RequestBody Source input,
            @AuthenticationPrincipal AuthUser user){
        requireSource(user);
        String reason=Objects.toString(input.reason(),"").trim();
        if(reason.length()>500)throw new IllegalArgumentException("审核意见最多 500 字");
        if(db.queryForList("""
            SELECT id FROM selection_candidates WHERE id=? AND revision=? AND status='READY'
            AND goods_id IS NULL FOR UPDATE
            """,id,input.revision()).isEmpty())throw new IllegalArgumentException("选品已处理或发生变化，请刷新");
        SelectionFlowController.requireProcessed(db,id);
        var rows=db.queryForList(MATCH+" AND g.id=? FOR UPDATE",id,input.goodsId());
        if(rows.size()!=1||!Objects.equals(input.goodsCode(),rows.get(0).get("goodsCode"))
                ||!Objects.equals(input.unit(),rows.get(0).get("unit")))
            throw new IllegalArgumentException("请重新核对同品类、未淘汰的启用货品及采购单位");
        db.update("""
            UPDATE selection_candidates SET status='APPROVED',goods_id=?,source_only=TRUE,
             updated_by=?,revision=revision+1 WHERE id=?
            """,input.goodsId(),user.id(),id);
        db.update("""
            INSERT INTO selection_reviews(candidate_id,revision,reviewer_id,decision,reason)
            VALUES (?,?,?,'APPROVE',?)
            """,id,input.revision(),user.id(),reason);
        return ApiResponse.ok(rows.get(0));
    }

    public record Review(long revision,String decision,String reason,Long warehouseId,String unit,
                         String mode,List<SalesSpecController.Shop> shops) {}

    @PostMapping("/{id}/review")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> review(@PathVariable long id,@RequestBody Review input,
            @AuthenticationPrincipal AuthUser user,HttpServletRequest request) {
        auth.requirePermission(user.id(),"selection.view");
        auth.requirePermission(user.id(),"selection.approve");
        String reason=Objects.toString(input.reason(),"").trim();
        boolean approve="APPROVE".equals(input.decision());
        if(reason.length()>500||(!approve&&(!"RETURN".equals(input.decision())||reason.isEmpty())))
            throw new IllegalArgumentException("退回请填写原因，审核意见最多 500 字");
        var rows=db.queryForList("""
            SELECT title,specification,category_id,purchase_price,notes,
                   JSON_UNQUOTE(JSON_EXTRACT(packing,'$.unit')) packUnit FROM selection_candidates
            WHERE id=? AND revision=? AND status='READY' AND goods_id IS NULL FOR UPDATE
            """,id,input.revision());
        if(rows.isEmpty())throw new IllegalArgumentException("该选品已处理或资料有变化，请刷新");
        Map<String,Object> result=Map.of("status","DRAFT");
        if(approve){
            SelectionFlowController.requireProcessed(db,id);
            auth.requirePermission(user.id(),"pricing.quote");
            result=create(id,rows.get(0),input,user,request);
        }else db.update("UPDATE selection_candidates SET image_stage=NULL,image_folder=NULL WHERE id=?",id);
        db.update("""
            INSERT INTO selection_reviews(candidate_id,revision,reviewer_id,decision,reason)
            VALUES (?,?,?,?,?)
            """,id,input.revision(),user.id(),input.decision(),reason);
        db.update("""
            UPDATE selection_candidates SET status=?,revision=revision+1,updated_by=?,goods_id=?,warehouse_id=?
            WHERE id=?
            """,result.get("status"),user.id(),result.get("goodsId"),approve?input.warehouseId():null,id);
        return ApiResponse.ok(result);
    }

    private Map<String,Object> create(long id,Map<String,Object> row,Review input,AuthUser user,HttpServletRequest request) {
        auth.requirePermission(user.id(),"warehouse.locations.view");
        auth.requirePermission(user.id(),"button.locations.manage");
        if(input.unit()==null||input.unit().isBlank()||input.warehouseId()==null||
                db.queryForList("SELECT id FROM warehouses WHERE id=? AND status='ACTIVE' FOR UPDATE",input.warehouseId()).isEmpty())
            throw new IllegalArgumentException("请填写计量单位并选择启用仓库");
        String unit=Objects.toString(row.get("packUnit"),"");
        if(!unit.isBlank()&&!unit.equals(input.unit().trim()))throw new IllegalArgumentException("采购单位与提审资料不一致");
        var shops=db.queryForList("SELECT shop_id FROM selection_shops WHERE candidate_id=? ORDER BY shop_id",Long.class,id);
        var specs=db.queryForList("SELECT suffix,units,weight_kg,length_cm,width_cm,height_cm FROM selection_specs WHERE candidate_id=? ORDER BY position_no",id);
        if(specs.isEmpty()||shops.isEmpty()||input.shops()==null||input.shops().stream().anyMatch(Objects::isNull)
                ||!shops.equals(input.shops().stream().map(SalesSpecController.Shop::id).sorted().toList()))
            throw new IllegalArgumentException("请核对提审的目标店铺和销售规格，缺失时请退回补齐");
        var created=goods.createGoods(Map.of("categoryId",row.get("category_id"),"requestKey",UUID.randomUUID().toString(),
                "goodsName",row.get("title"),"specification",row.get("specification"),"unit",input.unit().trim(),
                "referencePurchasePrice",row.get("purchase_price"),"note",row.get("notes")),user,request).data();
        long good=((Number)created.get("id")).longValue();
        String code=created.get("goodsCode").toString();
        var prices=SelectionFlowController.snapshot(db,id).supply();
        var skuIds=new ArrayList<Object>();
        for(var spec:specs){
            var generated=sales.generate(good,new SalesSpecController.Input((String)spec.get("suffix"),(BigDecimal)spec.get("units"),
                    input.shops(),input.mode()),user,request).data();
            skuIds.add(generated.get("skuId"));
            SelectionFlowController.bind(db,id,input.revision()+1,(String)spec.get("suffix"),generated.get("skuId"));
            if(prices!=null){
                var amount=prices.stream().filter(p->p.suffix().equals(spec.get("suffix"))).findFirst().orElseThrow().price();
                db.update("UPDATE skus SET weight=?,supply_price=? WHERE id=?",spec.get("weight_kg"),amount,generated.get("skuId"));
            }
            db.update("UPDATE skus SET length=?,width=?,height=? WHERE id=?",spec.get("length_cm"),
                    spec.get("width_cm"),spec.get("height_cm"),generated.get("skuId"));
        }
        boolean main=false;
        Set<Object> linked=new HashSet<>();
        for(var photo:db.queryForList("""
            SELECT asset_id,purpose FROM selection_images WHERE candidate_id=?
            ORDER BY (purpose='REFERENCE') DESC,position_no
            """,id)){
            if(!linked.add(photo.get("asset_id")))continue;
            images.link(Map.of("assetId",photo.get("asset_id"),"objectType","WAREHOUSE_GOODS","objectId",good,
                    "purpose",!main?"MAIN_IMAGE":"PRODUCT_PHOTO","isPrimary",!main),user,request);
            if(!main)for(Object sku:skuIds)
                images.link(Map.of("assetId",photo.get("asset_id"),"objectType","SKU","objectId",sku,
                        "purpose","MAIN_IMAGE","isPrimary",true),user,request);
            main=true;
        }
        boolean assigned=assign(input.warehouseId(),good,code,user,request);
        return Map.of("status","APPROVED","goodsId",good,"goodsCode",code,"assigned",assigned);
    }

    private boolean assign(long warehouse,long good,String code,AuthUser user,HttpServletRequest request){
        var bins=db.queryForList("""
            SELECT l.id FROM warehouse_location_policy l WHERE l.warehouse_id=? AND l.location_code=?
            AND l.zone_code='RC' AND l.bin_use='GOODS' AND l.status='ACTIVE' FOR UPDATE
            """,Long.class,warehouse,code);
        if(bins.size()!=1)return false;
        long bin=bins.get(0);
        if(!db.queryForList("""
            SELECT id FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE' FOR UPDATE
            """,bin).isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE
            """,bin).isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_goods_location_balances WHERE location_id=?
            AND (available_qty<>0 OR pending_putaway_qty<>0 OR locked_qty<>0 OR abnormal_qty<>0) FOR UPDATE
            """,bin).isEmpty())return false;
        locations.assign(Map.of("warehouseId",warehouse,"locationId",bin,"warehouseGoodsId",good),user,request);
        return true;
    }
}
