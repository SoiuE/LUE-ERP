package com.lue.erp.warehouse;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/warehouse-exceptions/retire/{id}")
public class RetirementReview {
    private final JdbcTemplate db;
    private final AuthService auth;
    public RetirementReview(JdbcTemplate db,AuthService auth){this.db=db;this.auth=auth;}

    // Include every composition generation and substitutes, even if the mapping was disabled.
    private static final String SKUS="""
        SELECT v.sku_id FROM sku_composition_versions v JOIN sku_composition_items i ON i.version_id=v.id
        WHERE i.warehouse_goods_id=? UNION SELECT sku_id FROM goods_sales_specs WHERE goods_id=?
        """;
    private static final String SHOPS="""
        SELECT m.id,m.shop_id shopId,sh.shop_name shop,m.platform_sku platformSku,m.sku_id skuId,
          s.internal_sku internalSku,m.review_version revision,m.status='ACTIVE' AND m.is_deleted=FALSE enabled,
          COALESCE(c.id,0) lastCheck,COALESCE(c.confirmed,0) checked,c.note,c.operator_id operatorId,c.checked_at checkedAt
        FROM shop_sku_mappings m JOIN shops sh ON sh.id=m.shop_id JOIN skus s ON s.id=m.sku_id
        LEFT JOIN retirement_shop_checks c ON c.id=(SELECT MAX(x.id) FROM retirement_shop_checks x
          WHERE x.retirement_id=? AND x.mapping_id=m.id AND x.mapping_version=m.review_version
            AND x.sku_id=m.sku_id AND x.shop_id=m.shop_id AND x.platform_sku=m.platform_sku)
        WHERE m.sku_id IN (
        """+SKUS+") ORDER BY sh.shop_name,m.id";

    private Map<String,Object> header(long id,AuthUser user,boolean lock){
        auth.requirePermission(user.id(),"warehouse.location_stock.view");
        auth.requirePermission(user.id(),"warehouse.retire.manage");
        var rows=db.queryForList("""
            SELECT r.id,r.goods_id goods,r.status,g.goods_code code,g.goods_name name,
              i.display_code displayCode,i.generation,CONCAT(i.display_code,'-V',i.generation+1) nextCode
            FROM goods_retirements r JOIN warehouse_goods g ON g.id=r.goods_id
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            WHERE r.id=? AND r.status<>'CANCELLED'
            """+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty())throw new IllegalArgumentException("淘汰单不存在或已撤销");
        return rows.get(0);
    }

    @GetMapping @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> inspect(@PathVariable long id,@AuthenticationPrincipal AuthUser user){
        var result=header(id,user,false);
        Object g=result.get("goods");
        List<Map<String,Object>> blocks=new ArrayList<>();
        if(!"CLEARED".equals(result.get("status")))blocks.add(Map.of("kind","清仓","ref","原位尚未复核","detail","请先完成清仓复核"));
        if(result.get("nextCode")==null)blocks.add(Map.of("kind","编码","ref","无正式发号记录","detail","须先核对历史编码"));
        else if(!db.queryForList("SELECT id FROM warehouse_goods WHERE goods_code=?",result.get("nextCode")).isEmpty())
            blocks.add(Map.of("kind","编码","ref",result.get("nextCode"),"detail","下一代内部编码已占用"));
        blocks.addAll(db.queryForList("""
            SELECT '库存' kind,CONCAT_WS(' / ',w.warehouse_name,COALESCE(l.location_code,'未定位')) ref,
              CONCAT('可用账面 ',b.available_qty,' · 锁定 ',b.locked_qty,' · 待上架 ',b.pending_putaway_qty,' · 异常 ',b.abnormal_qty) detail
            FROM warehouse_goods_location_balances b JOIN warehouses w ON w.id=b.warehouse_id
            LEFT JOIN warehouse_locations l ON l.id=b.location_id WHERE b.warehouse_goods_id=?
            AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.pending_putaway_qty<>0 OR b.abnormal_qty<>0)
            UNION ALL SELECT '仓级待处理',w.warehouse_name,CONCAT('待入 ',p.pending_inbound_qty,' · 待出 ',p.pending_outbound_qty)
            FROM warehouse_goods_pending_balances p JOIN warehouses w ON w.id=p.warehouse_id
            WHERE p.warehouse_goods_id=? AND (p.pending_inbound_qty<>0 OR p.pending_outbound_qty<>0)
            UNION ALL SELECT '成本账',w.warehouse_name,CONCAT('数量 ',c.quantity,' · 成本 ',c.total_cost)
            FROM warehouse_goods_costs c JOIN warehouses w ON w.id=c.warehouse_id
            WHERE c.warehouse_goods_id=? AND (c.quantity<>0 OR c.total_cost<>0)
            UNION ALL SELECT '采购',p.po_no,CONCAT(p.status,' · 订购 ',i.ordered_qty,' · 已收 ',i.received_qty)
            FROM purchase_orders p JOIN purchase_order_items i ON i.purchase_order_id=p.id
            WHERE i.warehouse_goods_id=? AND p.status NOT IN ('CLOSED','RECEIVED')
            UNION ALL SELECT '错发暂存',d.batch_no,CONCAT(d.location_code,' · 数量 ',d.quantity)
            FROM wrong_deliveries d JOIN purchase_order_items i ON i.id=d.order_item_id WHERE i.warehouse_goods_id=? AND d.returned_at IS NULL
            UNION ALL SELECT '异常预留',CONCAT('#',id),CONCAT(destination,' · 数量 ',quantity)
            FROM exception_reservations WHERE goods_id=? AND status='OPEN'
            UNION ALL SELECT '备货箱',box_code,'需核实并回收箱签' FROM bh_cards WHERE goods_id=? AND state IN ('ACTIVE','RESERVED')
            UNION ALL SELECT '换货待复验',e.reference_no,CONCAT('寄出 ',d.quantity,' · 尚未全部复验')
            FROM exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id
            WHERE d.warehouse_goods_id=? AND e.exchange_expected=TRUE AND d.quantity>COALESCE((
              SELECT SUM(o.quantity) FROM exception_actions a JOIN warehouse_goods_stock_documents o ON o.id=a.document_id
              WHERE a.origin_kind='SWAP' AND a.origin_id=d.id),0)
            UNION ALL SELECT '履约批次',d.dispatch_no,d.status FROM fulfillment_goods_tasks t
            JOIN fulfillment_dispatch_items i ON i.id=t.dispatch_item_id JOIN fulfillment_dispatches d ON d.id=i.dispatch_id
            WHERE t.warehouse_goods_id=? AND d.status IN ('PICKING','PICKED')
            """,g,g,g,g,g,g,g,g,g));
        blocks.addAll(db.queryForList("""
            SELECT DISTINCT '履约单' kind,f.document_no ref,CONCAT(f.local_status,' · ',COALESCE(i.platform_sku,'未匹配')) detail
            FROM fulfillment_documents f JOIN fulfillment_document_items i ON i.document_id=f.id
            WHERE f.local_status NOT IN ('SHIPPED','CANCELLED') AND (i.sku_id IN (
            """+SKUS+") OR EXISTS(SELECT 1 FROM shop_sku_mappings m WHERE m.platform_sku=i.platform_sku AND m.sku_id IN ("+SKUS+")))",g,g,g,g));
        blocks.addAll(db.queryForList("""
            SELECT DISTINCT 'SKU 组成' kind,s.internal_sku ref,CONCAT('启用版本 ',v.version_no,IF(i.substitute_for_item_id IS NULL,' · 主件',' · 替代件')) detail
            FROM sku_composition_items i JOIN sku_composition_versions v ON v.id=i.version_id
            JOIN skus s ON s.id=v.sku_id WHERE i.warehouse_goods_id=? AND v.status='ACTIVE'
            """,g));
        result.put("blocks",blocks);
        result.put("shops",db.queryForList(SHOPS,id,g,g));
        result.put("history",db.queryForList("""
            SELECT shop_id shopId,platform_sku platformSku,confirmed,note,operator_id operatorId,checked_at checkedAt
            FROM retirement_shop_checks WHERE retirement_id=? ORDER BY id DESC LIMIT 100
            """,id));
        return ApiResponse.ok(result);
    }

    public record Proof(long mapping,long revision,long lastCheck,boolean confirmed,String note){}
    @PostMapping @Transactional
    public ApiResponse<Map<String,Object>> record(@PathVariable long id,@RequestBody Proof p,@AuthenticationPrincipal AuthUser user){
        Object g=header(id,user,true).get("goods");
        if(p.note()==null||p.note().isBlank()||p.note().length()>500)throw new IllegalArgumentException("请填写核查凭证或撤销原因");
        db.queryForList("SELECT id FROM shop_sku_mappings WHERE id=? FOR UPDATE",p.mapping());
        var m=db.queryForList(SHOPS,id,g,g).stream().filter(row->((Number)row.get("id")).longValue()==p.mapping()).findFirst()
            .orElseThrow(()->new IllegalArgumentException("映射不属于该货品"));
        if(((Number)m.get("revision")).longValue()!=p.revision()||((Number)m.get("lastCheck")).longValue()!=p.lastCheck()
            ||((Number)m.get("checked")).intValue()==(p.confirmed()?1:0))throw new IllegalArgumentException("核查状态已变化，请刷新");
        if(p.confirmed()&&((Number)m.get("enabled")).intValue()!=0)throw new IllegalArgumentException("请先停用 ERP 店铺映射");
        db.update("""
            INSERT INTO retirement_shop_checks(retirement_id,mapping_id,mapping_version,shop_id,platform_sku,sku_id,confirmed,note,operator_id)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,id,p.mapping(),p.revision(),m.get("shopId"),m.get("platformSku"),m.get("skuId"),p.confirmed(),p.note().trim(),user.id());
        return ApiResponse.ok(Map.of("saved",true));
    }
}
