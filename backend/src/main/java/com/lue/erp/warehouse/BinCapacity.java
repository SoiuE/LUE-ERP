package com.lue.erp.warehouse;

import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;

public final class BinCapacity {
    private BinCapacity() {}

    public static void validate(BigDecimal value){
        if(value!=null && (value.signum()<=0 || value.stripTrailingZeros().scale()>4 ||
                value.compareTo(BigDecimal.TEN.pow(14))>=0))
            throw new IllegalArgumentException("容量须大于零，最多 14 位整数和 4 位小数");
    }

    public static BigDecimal used(JdbcTemplate db,long location,boolean lock){
        return db.queryForList("""
                SELECT GREATEST(available_qty,0)+GREATEST(locked_qty,0)+
                       GREATEST(pending_putaway_qty,0)+GREATEST(abnormal_qty,0)
                FROM warehouse_goods_location_balances WHERE location_id=?
                """+(lock?" FOR UPDATE":""),BigDecimal.class,location)
                .stream().reduce(BigDecimal.ZERO,BigDecimal::add);
    }

    static void requireUnreserved(JdbcTemplate db,long location){
        if(!db.queryForList("SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' AND task_type IN ('SPLIT','WRONG','EXCEPTION') FOR UPDATE",location).isEmpty())
            throw new IllegalArgumentException("目标库位有分箱任务、异常预留或错发暂存，请先完成处理");
    }

    public static void requireRoom(JdbcTemplate db,long warehouse,long location,BigDecimal incoming){
        if(incoming.signum()<=0)return;
        var row=db.queryForMap("SELECT capacity_qty,location_code FROM warehouse_locations WHERE warehouse_id=? AND id=? FOR UPDATE",warehouse,location);
        requireUnreserved(db,location);
        BigDecimal limit=(BigDecimal)row.get("capacity_qty");
        if(limit==null)return;
        BigDecimal free=limit.subtract(used(db,location,true));
        if(free.compareTo(incoming)<0) throw new IllegalArgumentException(
            "库位 "+row.get("location_code")+" 仅剩 "+free.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString()+"，请拆分或改选库位");
    }
}
