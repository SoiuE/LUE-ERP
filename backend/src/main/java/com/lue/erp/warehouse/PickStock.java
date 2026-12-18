package com.lue.erp.warehouse;

import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;

final class PickStock {
    private PickStock() {}

    // Lock the balance first. A current read sees picks committed while this request waited.
    static BigDecimal free(JdbcTemplate db,long warehouse,long goods,long location) {
        var balances=db.queryForList("""
            SELECT available_qty FROM warehouse_goods_location_balances
            WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? FOR UPDATE
            """,BigDecimal.class,warehouse,goods,location);
        if(balances.isEmpty())return BigDecimal.ZERO;
        var held=db.queryForList("""
            SELECT p.picked_qty-p.shipped_qty FROM fulfillment_goods_picks p
            JOIN fulfillment_goods_tasks t ON t.id=p.task_id
            JOIN fulfillment_dispatch_items i ON i.id=t.dispatch_item_id
            JOIN fulfillment_dispatches d ON d.id=i.dispatch_id
            WHERE p.warehouse_id=? AND t.warehouse_goods_id=? AND p.location_id=?
              AND d.status IN ('PICKING','PICKED') FOR UPDATE
            """,BigDecimal.class,warehouse,goods,location);
        return balances.get(0).subtract(held.stream().reduce(BigDecimal.ZERO,BigDecimal::add));
    }

    static BigDecimal require(JdbcTemplate db,long warehouse,long goods,long location,BigDecimal qty) {
        BigDecimal free=free(db,warehouse,goods,location);
        if(free.compareTo(qty)<0)throw new IllegalArgumentException("来源库存不足或已被履约占用，剩余可用 "+
            free.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString()+"，请刷新或分箱");
        return free.subtract(qty);
    }
}
