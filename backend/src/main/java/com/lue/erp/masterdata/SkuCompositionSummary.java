package com.lue.erp.masterdata;

import org.springframework.jdbc.core.JdbcTemplate;
import java.math.*;
import java.time.*;
import java.util.*;

final class SkuCompositionSummary {
    private static final String CURRENT="""
        v.status='ACTIVE' AND (v.effective_from IS NULL OR v.effective_from<=?)
        AND (v.effective_to IS NULL OR v.effective_to>=?) AND i.substitute_for_item_id IS NULL
        """;
    static String marks(int size){return String.join(",",Collections.nCopies(size,"?"));}
    static Object[] args(Collection<?> ids){
        var today=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var args=new ArrayList<Object>(List.of(today,today));
        args.addAll(ids);
        return args.toArray();
    }
    static List<Map<String,Object>> children(JdbcTemplate db,List<Long> goods,boolean mappings){
        var rows=db.queryForList("""
            SELECT DISTINCT i.warehouse_goods_id goodsId,s.id,s.internal_sku internalSku,s.specification
            FROM sku_composition_items i JOIN sku_composition_versions v ON v.id=i.version_id
            JOIN skus s ON s.id=v.sku_id AND s.is_deleted=FALSE
            WHERE
            """+CURRENT+" AND i.warehouse_goods_id IN ("+marks(goods.size())+") ORDER BY s.internal_sku",args(goods));
        enrich(db,rows);
        if(mappings&&!rows.isEmpty()){
            var ids=rows.stream().map(r->r.get("id")).distinct().toList();
            var shops=new HashMap<Object,List<Map<String,Object>>>();
            for(var item:db.queryForList("""
                SELECT m.sku_id id,t.shop_name shopName,m.platform_sku platformSku
                FROM shop_sku_mappings m JOIN shops t ON t.id=m.shop_id AND t.is_deleted=FALSE
                WHERE m.status='ACTIVE' AND m.is_deleted=FALSE AND m.sku_id IN (
                """+marks(ids.size())+") ORDER BY t.shop_name,m.platform_sku",ids.toArray()))
                shops.computeIfAbsent(item.get("id"),k->new ArrayList<>()).add(item);
            for(var row:rows)row.put("shops",shops.getOrDefault(row.get("id"),List.of()));
        }
        return rows;
    }
    static void enrich(JdbcTemplate db,List<Map<String,Object>> rows){
        if(rows.isEmpty())return;
        var ids=rows.stream().map(r->r.get("id")).distinct().toList();
        var parts=new HashMap<Object,List<Map<String,Object>>>();
        for(var item:db.queryForList("""
            SELECT v.sku_id id,v.id versionId,g.goods_code code,i.quantity,g.reference_purchase_price fallbackPrice,
              (SELECT r.actual_unit_price FROM purchase_receipts r WHERE r.warehouse_goods_id=g.id
                AND r.received_qty>0 AND r.actual_unit_price IS NOT NULL ORDER BY r.received_at DESC,r.id DESC LIMIT 1) latest
            FROM sku_composition_versions v JOIN sku_composition_items i ON v.id=i.version_id
            JOIN warehouse_goods g ON g.id=i.warehouse_goods_id
            WHERE
            """+CURRENT+" AND v.sku_id IN ("+marks(ids.size())+") ORDER BY i.id",args(ids)))
            parts.computeIfAbsent(item.get("id"),k->new ArrayList<>()).add(item);
        for(var row:rows){
            var items=parts.getOrDefault(row.get("id"),List.of());
            if(items.isEmpty())continue;
            var codes=new LinkedHashSet<String>();
            var total=BigDecimal.ZERO;
            boolean fallback=false,valid=true;
            for(var item:items){
                codes.add(item.get("code").toString());
                var price=(BigDecimal)item.get("latest");
                if(price==null){fallback=true;price=(BigDecimal)item.get("fallbackPrice");}
                if(price==null||!Objects.equals(item.get("versionId"),items.get(0).get("versionId")))valid=false;
                else total=total.add(price.multiply((BigDecimal)item.get("quantity")));
            }
            row.put("goodsCodes",String.join(" / ",codes));
            if(valid)row.put("compositionPrice",total.setScale(4,RoundingMode.HALF_UP));
            row.put("priceBasis",!valid?"请检查组成或价格":fallback?"含参考价":"最近实收");
        }
    }
}
