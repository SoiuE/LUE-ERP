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
            SELECT title,specification,category_id,purchase_price,notes FROM selection_candidates
            WHERE id=? AND revision=? AND status='READY' AND goods_id IS NULL FOR UPDATE
            """,id,input.revision());
        if(rows.isEmpty())throw new IllegalArgumentException("该选品已处理或资料有变化，请刷新");
        Map<String,Object> result=Map.of("status","DRAFT");
        if(approve)result=create(id,rows.get(0),input,user,request);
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
        var shops=db.queryForList("SELECT shop_id FROM selection_shops WHERE candidate_id=? ORDER BY shop_id",Long.class,id);
        var specs=db.queryForList("SELECT suffix,units FROM selection_specs WHERE candidate_id=? ORDER BY position_no",id);
        if(specs.isEmpty()||shops.isEmpty()||input.shops()==null||input.shops().stream().anyMatch(Objects::isNull)
                ||!shops.equals(input.shops().stream().map(SalesSpecController.Shop::id).sorted().toList()))
            throw new IllegalArgumentException("请核对提审的目标店铺和销售规格，缺失时请退回补齐");
        var created=goods.createGoods(Map.of("categoryId",row.get("category_id"),"requestKey",UUID.randomUUID().toString(),
                "goodsName",row.get("title"),"specification",row.get("specification"),"unit",input.unit().trim(),
                "referencePurchasePrice",row.get("purchase_price"),"note",row.get("notes")),user,request).data();
        long good=((Number)created.get("id")).longValue();
        String code=created.get("goodsCode").toString();
        for(var spec:specs){
            sales.generate(good,new SalesSpecController.Input((String)spec.get("suffix"),(BigDecimal)spec.get("units"),
                    input.shops(),input.mode()),user,request);
        }
        boolean main=false;
        Set<Object> linked=new HashSet<>();
        for(var photo:db.queryForList("""
            SELECT asset_id,purpose FROM selection_images WHERE candidate_id=?
            ORDER BY (purpose='FINAL') DESC,position_no
            """,id)){
            if(!linked.add(photo.get("asset_id")))continue;
            boolean finished="FINAL".equals(photo.get("purpose"));
            images.link(Map.of("assetId",photo.get("asset_id"),"objectType","WAREHOUSE_GOODS","objectId",good,
                    "purpose",finished?"MAIN_IMAGE":"PRODUCT_PHOTO","isPrimary",finished&&!main),user,request);
            main|=finished;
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
