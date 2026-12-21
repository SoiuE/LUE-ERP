package com.lue.erp.masterdata;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/pricing")
public class PricingController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final WarehouseGoodsController goods;
    private static final BigDecimal HUNDRED=BigDecimal.valueOf(100);

    public PricingController(JdbcTemplate db,AuthService auth,WarehouseGoodsController goods){
        this.db=db;
        this.auth=auth;
        this.goods=goods;
    }

    public record Rule(String name,BigDecimal targetProfit,BigDecimal discount,BigDecimal fixed,String rounding,Long previous){}
    public record Quote(long ruleId,Long warehouseId,Long shopId,String suffix,BigDecimal packaging,
                        BigDecimal declared,BigDecimal approved,String note,BigDecimal expectedGoods,boolean save,BigDecimal targetProfit,BigDecimal discount){}

    private static BigDecimal number(BigDecimal value,int scale,boolean positive){
        if(value==null||value.signum()<(positive?1:0)||value.stripTrailingZeros().scale()>scale||
                value.compareTo(BigDecimal.TEN.pow(10))>=0)
            throw new IllegalArgumentException("请核对金额和比例，报价需大于零，金额最多保留 "+scale+" 位小数");
        return value;
    }

    private static void validatePricing(BigDecimal target,BigDecimal discount){
        if(target==null||target.signum()<0)throw new IllegalArgumentException("请填写非负的每件目标利润（元）");
        number(target,4,false);
        if(discount==null||discount.signum()<=0||discount.compareTo(HUNDRED)>0||discount.stripTrailingZeros().scale()>4)
            throw new IllegalArgumentException("活动折扣须大于 0 且不超过 100，最多四位小数，七折填 70");
    }

    @PostMapping("/rules") @Transactional
    public ApiResponse<Long> rule(@RequestBody Rule input,@AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"pricing.quote");
        auth.requirePermission(user.id(),"pricing.rules");
        String name=Objects.toString(input.name(),"").trim();
        if(name.isBlank()||name.length()>60||!Set.of("CENT","TENTH","NEAREST").contains(Objects.toString(input.rounding(),"")))
            throw new IllegalArgumentException("请填写模板名和舍入方式");
        validatePricing(input.targetProfit(),input.discount());
        number(input.fixed(),4,false);
        var prior=db.queryForList("SELECT id,version_no FROM pricing_rules WHERE name=? ORDER BY version_no DESC LIMIT 1 FOR UPDATE",name);
        if(!Objects.equals(input.previous(),prior.isEmpty()?null:prior.get(0).get("id")))
            throw new IllegalArgumentException("存在同名模板或版本已更新，请重开后选最新版本");
        int version=prior.isEmpty()?1:((Number)prior.get(0).get("version_no")).intValue()+1;
        db.update("""
            INSERT INTO pricing_rules(name,version_no,margin,fee,target_profit,discount_pct,fixed_cost,rounding,created_by)
            VALUES(?,?,0,0,?,?,?,?,?)
            """,name,version,input.targetProfit(),input.discount(),input.fixed(),input.rounding(),user.id());
        return ApiResponse.ok(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
    }

    private boolean check(String type,long id,AuthUser user){
        auth.requirePermission(user.id(),"pricing.quote");
        if("XP".equals(type)){
            auth.requirePermission(user.id(),"selection.view");
            return true;
        }
        if(!"SKU".equals(type))throw new IllegalArgumentException("定价对象无效");
        for(var p:List.of("master.skus.view","master.compositions.view","sku.cost.preview"))auth.requirePermission(user.id(),p);
        return false;
    }

    private List<Map<String,Object>> shops(boolean xp,long id,AuthUser user){
        if(!auth.hasPermission(user.id(),"master.shops.view")||(!xp&&!auth.hasPermission(user.id(),"master.mappings.view")))return List.of();
        String join=xp?"JOIN selection_shops a ON a.shop_id=s.id WHERE a.candidate_id=?":
            "JOIN shop_sku_mappings a ON a.shop_id=s.id WHERE a.sku_id=? AND a.status='ACTIVE' AND a.is_deleted=FALSE";
        return db.queryForList("SELECT DISTINCT s.id,s.shop_name name FROM shops s "+join+" AND s.status='ACTIVE' AND s.is_deleted=FALSE ORDER BY name",id);
    }

    @GetMapping("/{type}/{id}") @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> context(@PathVariable String type,@PathVariable long id,@AuthenticationPrincipal AuthUser user){
        boolean xp=check(type,id,user);
        var specs=xp?db.queryForList("""
            SELECT s.suffix,ROUND(s.units*c.purchase_price,4) cost FROM selection_specs s
            JOIN selection_candidates c ON c.id=s.candidate_id WHERE c.id=? ORDER BY s.position_no
            """,id):List.of();
        var rules=db.queryForList("""
            SELECT r.id,r.name,r.version_no versionNo,r.target_profit targetProfit,r.discount_pct discount,r.fixed_cost fixedCost,r.rounding
            FROM pricing_rules r WHERE NOT EXISTS(SELECT 1 FROM pricing_rules n WHERE n.name=r.name AND n.version_no>r.version_no)
            ORDER BY r.name
            """);
        var history=db.queryForList("""
            SELECT q.id,q.suffix,q.goods_cost goodsCost,q.packaging,q.suggested,q.declared,q.approved,q.profit,
                   q.target_profit targetProfit,q.discount_pct discount,q.activity_price activityPrice,q.margin_pct marginPct,q.note,q.created_at createdAt,r.name,r.version_no versionNo,r.fee,r.margin,
                   r.fixed_cost fixedCost,r.rounding,w.warehouse_name warehouseName,u.display_name operator,
                   IF(?,s.shop_name,NULL) shopName,q.shop_id IS NOT NULL scoped
            FROM pricing_records q JOIN pricing_rules r ON r.id=q.rule_id JOIN users u ON u.id=q.created_by
            LEFT JOIN warehouses w ON w.id=q.warehouse_id LEFT JOIN shops s ON s.id=q.shop_id
            WHERE q.subject_type=? AND q.subject_id=? ORDER BY q.id DESC LIMIT 100
            """,auth.hasPermission(user.id(),"master.shops.view"),type,id);
        return ApiResponse.ok(Map.of("rules",rules,"history",history,"specs",specs,"shops",shops(xp,id,user)));
    }

    @PostMapping("/{type}/{id}") @Transactional
    public ApiResponse<Map<String,Object>> quote(@PathVariable String type,@PathVariable long id,@RequestBody Quote input,
            @AuthenticationPrincipal AuthUser user){
        boolean xp=check(type,id,user);
        if(input.shopId()!=null&&shops(xp,id,user).stream().noneMatch(x->input.shopId().equals(x.get("id"))))
            throw new IllegalArgumentException("请选择当前关联的启用店铺");
        String suffix=xp?Objects.toString(input.suffix(),""):"";
        BigDecimal base,pack;
        if(xp){
            var found=db.queryForList("""
                SELECT ROUND(s.units*c.purchase_price,4) cost FROM selection_specs s JOIN selection_candidates c ON c.id=s.candidate_id
                WHERE c.id=? AND BINARY s.suffix=BINARY ? FOR UPDATE
                """,BigDecimal.class,id,suffix);
            if(found.size()!=1||found.get(0)==null)throw new IllegalArgumentException("请先保存选品规格及采购单价");
            base=found.get(0);
            pack=number(input.packaging(),4,false);
        }else{
            if(input.warehouseId()==null)throw new IllegalArgumentException("请选择仓库");
            var cost=goods.costPreview(id,input.warehouseId(),user).data();
            if(!Boolean.TRUE.equals(cost.get("complete")))throw new IllegalArgumentException("请先配置 SKU 货品组成");
            base=(BigDecimal)cost.get("goodsCost");
            pack=(BigDecimal)cost.get("packageCost");
            if(input.packaging()==null||pack.compareTo(input.packaging())!=0)throw new IllegalArgumentException("包材成本已变化，请刷新成本试算");
        }
        if(base.signum()<=0||input.expectedGoods()==null||base.compareTo(input.expectedGoods())!=0)
            throw new IllegalArgumentException("货品成本为零或已变化，请核对后重新打开");
        var rules=db.queryForList("SELECT * FROM pricing_rules WHERE id=? FOR UPDATE",input.ruleId());
        if(rules.isEmpty())throw new IllegalArgumentException("请选择定价模板");
        var r=rules.get(0);
        if(!db.queryForList("SELECT id FROM pricing_rules WHERE name=? AND version_no>? FOR UPDATE",r.get("name"),r.get("version_no")).isEmpty())
            throw new IllegalArgumentException("规则已有新版本，请重新打开");
        if(r.get("discount_pct")==null)throw new IllegalArgumentException("旧模板须先新增固定利润版本");
        BigDecimal target=input.targetProfit(),discount=input.discount();
        validatePricing(target,discount);
        BigDecimal cost=base.add(pack).add((BigDecimal)r.get("fixed_cost"));
        String rounding=r.get("rounding").toString();
        BigDecimal suggested=cost.add(target).movePointRight(2).divide(discount,
            "TENTH".equals(rounding)?1:2,"NEAREST".equals(rounding)?RoundingMode.HALF_UP:RoundingMode.CEILING);
        if(input.declared()!=null)number(input.declared(),2,true);
        if(input.approved()!=null)number(input.approved(),2,true);
        BigDecimal price=input.approved()!=null?input.approved():input.declared()!=null?input.declared():suggested;
        if(price.signum()==0)throw new IllegalArgumentException("舍入后价格为零，请选择向上取整");
        BigDecimal activityPrice=price.multiply(discount).movePointLeft(2);
        BigDecimal profit=activityPrice.subtract(cost);
        boolean below=profit.compareTo(target)<0;
        BigDecimal rate=profit.movePointRight(2).divide(activityPrice,4,RoundingMode.HALF_UP);
        profit=profit.setScale(4,RoundingMode.HALF_UP);
        String note=Objects.toString(input.note(),"").trim();
        if(note.length()>500)throw new IllegalArgumentException("备注最多500字");
        if(input.save())db.update("""
            INSERT INTO pricing_records(subject_type,subject_id,suffix,warehouse_id,shop_id,rule_id,goods_cost,packaging,
              suggested,declared,approved,profit,margin_pct,note,created_by,target_profit,discount_pct,activity_price) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,type,id,suffix,xp?null:input.warehouseId(),input.shopId(),input.ruleId(),base,pack,suggested,
                input.declared(),input.approved(),profit,rate,note,user.id(),target,discount,activityPrice);
        return ApiResponse.ok(Map.of("suggested",suggested,"price",price,"profit",profit,"marginPct",rate,"cost",cost,"activityPrice",activityPrice,"below",below));
    }
}
