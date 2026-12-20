package com.lue.erp.masterdata;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import com.lue.erp.mapping.ShopSkuMappingService;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/warehouse-goods/{id}/sales-specs")
public class SalesSpecController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final WarehouseGoodsController goods;
    private final ShopSkuMappingService mappings;

    public SalesSpecController(JdbcTemplate db, AuthService auth, WarehouseGoodsController goods, ShopSkuMappingService mappings) {
        this.db=db;
        this.auth=auth;
        this.goods=goods;
        this.mappings=mappings;
    }

    private void check(AuthUser user) {
        for(String permission: List.of("master.goods.view","button.goods.manage","master.skus.view",
                "master.compositions.view","button.compositions.manage","master.shops.view",
                "master.mappings.view","master.data.manage")) auth.requirePermission(user.id(),permission);
    }

    @GetMapping
    public ApiResponse<Map<String,Object>> options(@PathVariable long id,@AuthenticationPrincipal AuthUser user) {
        check(user);
        return ApiResponse.ok(Map.of("shops",db.queryForList("""
                SELECT s.id,s.shop_name name,p.prefix FROM shops s LEFT JOIN shop_sku_prefixes p ON p.shop_id=s.id
                WHERE s.status='ACTIVE' AND s.is_deleted=FALSE ORDER BY s.id
                """),"specs",db.queryForList("SELECT suffix,units FROM goods_sales_specs WHERE goods_id=? ORDER BY sku_id",id)));
    }

    public record Shop(long id,String prefix) {}
    public record Input(String suffix,BigDecimal units,List<Shop> shops,String mode) {}

    @PostMapping
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> generate(@PathVariable long id,@RequestBody Input body,
            @AuthenticationPrincipal AuthUser user,HttpServletRequest request) {
        check(user);
        String suffix=Objects.toString(body.suffix(),"").trim();
        if(!suffix.matches("[a-zA-Z0-9]{1,32}") || body.units()==null || body.units().signum()<=0
                || body.units().stripTrailingZeros().scale()>4 || body.units().compareTo(BigDecimal.TEN.pow(14))>=0)
            throw new IllegalArgumentException("请填写英文数字规格和大于零的用量，最多四位小数");
        if(body.shops()==null || body.shops().isEmpty() || body.shops().size()>100 ||
                body.shops().stream().anyMatch(Objects::isNull) ||
                body.shops().stream().map(Shop::id).distinct().count()!=body.shops().size() ||
                !List.of("JIT","WAREHOUSE").contains(Objects.toString(body.mode(),"")))
            throw new IllegalArgumentException("请选择不同的店铺和有效的订单模式");
        var rows=db.queryForList("""
            SELECT g.goods_code code,g.goods_name name,i.display_code displayCode,i.generation
            FROM warehouse_goods g JOIN goods_code_issues i ON g.id=i.goods_id
            WHERE g.id=? AND g.status='ACTIVE' AND g.is_deleted=FALSE FOR UPDATE
            """,id);
        if(rows.isEmpty()) throw new IllegalArgumentException("仅启用且已正式发号的货品可生成 SKU");
        if(!db.queryForList("SELECT id FROM goods_retirements WHERE live_goods=? FOR UPDATE",id).isEmpty())
            throw new IllegalArgumentException("淘汰中或已清空货品不能新增销售规格或扩店");
        var row=rows.get(0);
        int generation=((Number)row.get("generation")).intValue();
        String code=row.get("displayCode")+(generation>1?"-V"+generation:"");
        if(!code.equals(row.get("code"))) throw new IllegalArgumentException("货品代次与编码不符");
        String internal=code+"-"+suffix.toUpperCase(Locale.ROOT);
        long sku=resolveSpec(id,internal,row.get("name").toString(),suffix,body.units(),user,request);
        List<String> platforms=new ArrayList<>();
        for(Shop shop:body.shops().stream().sorted(Comparator.comparingLong(Shop::id)).toList()) {
            String prefix=Objects.toString(shop.prefix(),"").trim().toUpperCase(Locale.ROOT);
            bindPrefix(shop.id(),prefix,user,request);
            String platform=prefix+"-"+code+"-"+suffix;
            var existing=db.queryForList("""
                SELECT platform_sku,default_order_mode,status,is_deleted FROM shop_sku_mappings
                WHERE shop_id=? AND sku_id=? FOR UPDATE
                """,shop.id(),sku);
            if(existing.isEmpty()) {
                mappings.create(Map.of("shopId",shop.id(),"platformSku",platform,"skuId",sku,"defaultOrderMode",body.mode()),user,request);
            } else {
                var first=existing.get(0);
                if(existing.size()!=1 || !platform.equals(first.get("platform_sku")) || !body.mode().equals(first.get("default_order_mode"))
                        || !"ACTIVE".equals(first.get("status")) || Boolean.TRUE.equals(first.get("is_deleted")))
                    throw new IllegalArgumentException("该店已有映射，请核对 "+first.get("platform_sku")+" 的状态与订单模式");
            }
            platforms.add(platform);
        }
        return ApiResponse.ok(Map.of("internalSku",internal,"platformSkus",platforms,"skuId",sku));
    }

    private void bindPrefix(long shop,String prefix,AuthUser user,HttpServletRequest request) {
        if(!prefix.matches("[A-Z][A-Z0-9]{0,15}") || db.queryForList(
                "SELECT id FROM shops WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE FOR UPDATE",shop).isEmpty())
            throw new IllegalArgumentException("店铺未启用或前缀无效");
        var saved=db.queryForList("SELECT prefix FROM shop_sku_prefixes WHERE shop_id=?",String.class,shop);
        if(saved.isEmpty()) {
            if(!db.queryForList("SELECT shop_id FROM shop_sku_prefixes WHERE prefix=?",prefix).isEmpty())
                throw new IllegalArgumentException("店铺前缀已占用："+prefix);
            db.update("INSERT INTO shop_sku_prefixes(shop_id,prefix) VALUES (?,?)",shop,prefix);
            db.update("""
                INSERT INTO operation_logs(user_id,username,action,resource_type,resource_id,detail,ip_address,success)
                VALUES (?,?,'shop.prefix','shop',?,JSON_OBJECT('prefix',?),?,TRUE)
                """,user.id(),user.username(),String.valueOf(shop),prefix,request.getRemoteAddr());
        } else if(!saved.get(0).equals(prefix)) throw new IllegalArgumentException("店铺前缀已固定，请刷新");
    }

    private long resolveSpec(long id,String internal,String name,String suffix,BigDecimal units,AuthUser user,HttpServletRequest request) {
        var specs=db.queryForList("""
            SELECT s.id,s.internal_sku,t.suffix,t.units FROM goods_sales_specs t JOIN skus s ON s.id=t.sku_id
            WHERE t.goods_id=? AND t.suffix=? FOR UPDATE
            """,id,suffix);
        if(!specs.isEmpty()) {
            var spec=specs.get(0);
            long sku=((Number)spec.get("id")).longValue();
            if(!internal.equals(spec.get("internal_sku")) || !suffix.equals(spec.get("suffix")) ||
                    units.compareTo((BigDecimal)spec.get("units"))!=0 || db.queryForList("""
                    SELECT s.id FROM skus s JOIN sku_composition_versions v ON v.sku_id=s.id
                    JOIN sku_composition_items i ON i.version_id=v.id
                    WHERE s.id=? AND s.status='ACTIVE' AND s.is_deleted=FALSE AND v.status='ACTIVE'
                    AND v.effective_from IS NULL AND v.effective_to IS NULL AND i.warehouse_goods_id=? AND i.quantity=?
                    AND (SELECT COUNT(*) FROM sku_composition_items WHERE version_id=v.id)=1
                    """,sku,id,units).size()!=1)
                throw new IllegalArgumentException("已有规格、状态或组成不一致，请核对 "+internal);
            return sku;
        }
        if(!db.queryForList("SELECT id FROM skus WHERE internal_sku=?",internal).isEmpty())
            throw new IllegalArgumentException("内部 SKU 已存在，请先核对历史关系："+internal);
        db.update("INSERT INTO skus(internal_sku,product_name,specification) VALUES (?,?,?)",internal,name,suffix);
        long sku=Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
        db.update("INSERT INTO goods_sales_specs(sku_id,goods_id,suffix,units) VALUES (?,?,?,?)",sku,id,suffix,units);
        goods.createVersion(sku,Map.of("changeReason","按货品销售规格生成 "+internal,
                "items",List.of(new HashMap<>(Map.of("warehouseGoodsId",id,"quantity",units)))),user,request);
        return sku;
    }
}
