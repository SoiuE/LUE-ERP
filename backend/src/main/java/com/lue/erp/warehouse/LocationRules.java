package com.lue.erp.warehouse;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Map;

final class LocationRules {
    private LocationRules() {}

    static final Map<String,String> ZONES=Map.of(
        "RC","日常存放区","BH","备货区","DS","待上架区","BC","包材存放区",
        "TT","淘汰品区","PT","平台退回区","CC","采购残次区","TG","待退供应商区");

    static String type(String zone){
        return switch(zone){
            case "RC" -> "PRIMARY_PICK";
            case "BH","BC" -> "STORAGE";
            case "DS" -> "PENDING_PUTAWAY";
            case "TT","PT","CC","TG" -> "QUARANTINE";
            default -> throw new IllegalArgumentException("旧区域待核查，请选择标准存放区域");
        };
    }

    static String derive(JdbcTemplate db,long level,Object requested){
        String zone=db.queryForObject("""
            SELECT a.node_code FROM warehouse_location_nodes v
            JOIN warehouse_location_nodes s ON s.id=v.parent_id
            JOIN warehouse_location_nodes a ON a.id=s.parent_id
            WHERE v.id=? AND a.node_kind='AREA'
            """,String.class,level);
        String expected=type(zone);
        if(requested!=null&&!expected.equals(requested))
            throw new IllegalArgumentException("库位类型与所属区域不符，请刷新后重试");
        return expected;
    }

    static boolean primary(JdbcTemplate db,long warehouse,long goods,long location){
        var rows=db.queryForList("""
            SELECT l.zone_code FROM warehouse_location_policy l
            JOIN warehouse_goods g ON g.id=?
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            WHERE l.id=? AND l.warehouse_id=? AND l.status='ACTIVE' AND l.bin_use='GOODS'
              AND (l.zone_code='BH' OR l.location_code=COALESCE(i.display_code,g.goods_code))
            FOR UPDATE
            """,String.class,goods,location,warehouse);
        if(rows.isEmpty())throw new IllegalArgumentException("请选择同名日常主位或备货箱");
        if(!db.queryForList("""
            SELECT id FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE'
            AND warehouse_goods_id<>? FOR UPDATE
            """,location,goods).isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_goods_location_balances WHERE location_id=? AND warehouse_goods_id<>?
            AND (available_qty<>0 OR pending_putaway_qty<>0 OR locked_qty<>0 OR abnormal_qty<>0) FOR UPDATE
            """,location,goods).isEmpty())throw new IllegalArgumentException("该位置已有其他货品，不能混放");
        if(!db.queryForList("""
            SELECT z.location_id FROM bh_slots z LEFT JOIN bh_cards c ON c.live_location=z.location_id
            AND c.state='ACTIVE' AND c.goods_id=? WHERE z.location_id=? AND c.id IS NULL FOR UPDATE
            """,goods,location).isEmpty())throw new IllegalArgumentException("空备货箱请从待上架分箱开箱，已开箱只能存放原货品");
        boolean primary="RC".equals(rows.get(0));
        if(primary&&!db.queryForList("""
            SELECT id FROM warehouse_goods_location_assignments WHERE warehouse_id=? AND warehouse_goods_id=?
              AND location_id<>? AND is_primary_pick=TRUE AND status='ACTIVE' FOR UPDATE
            """,warehouse,goods,location).isEmpty())throw new IllegalArgumentException("该货品已有其他主位，请先核查旧绑定");
        return primary;
    }
}
