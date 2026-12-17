package com.lue.erp.warehouse;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Locale;

final class ReserveBoxes {
    private ReserveBoxes(){}

    static void reserve(JdbcTemplate db,long wh,long goods,long location,long claim,String reason){
        var slots=db.queryForList("""
            SELECT z.*,c.goods_id,c.state,COALESCE(i.display_code,g.goods_code) product
            FROM bh_slots z JOIN warehouse_goods g ON g.id=?
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            LEFT JOIN bh_cards c ON c.live_location=z.location_id
            WHERE z.location_id=? AND z.warehouse_id=? FOR UPDATE
            """,goods,location,wh);
        if(slots.isEmpty())return;
        var slot=slots.get(0);
        if(slot.get("state")!=null){
            if("ACTIVE".equals(slot.get("state")) && Long.valueOf(goods).equals(slot.get("goods_id")))return;
            throw new IllegalArgumentException("备货箱已占用，请刷新");
        }
        String product=slot.get("product").toString();
        if(!product.matches(slot.get("category")+"-[0-9]{4,9}"))throw new IllegalArgumentException("备货品类不匹配");
        int no=Integer.parseInt(product.substring(product.indexOf('-')+1));
        if(reason==null && (no<(int)slot.get("first_no")||no>(int)slot.get("last_no")))throw new IllegalArgumentException("货号超出本层范围");
        int seq=db.queryForObject("""
            SELECT COALESCE(MAX(sequence_no),0) FROM bh_cards
            WHERE warehouse_id=? AND display_code=? AND state<>'CANCELLED'
            """,Integer.class,wh,product);
        String label;
        do {
            seq++;
            label="BH-"+product+(seq==1?"":String.format(Locale.ROOT,"-%02d",seq));
        } while(!db.queryForList("SELECT id FROM warehouse_locations WHERE warehouse_id=? AND (location_code=? OR scan_code=?) FOR UPDATE",wh,label,label).isEmpty()
            ||!db.queryForList("SELECT location_id FROM bh_slots WHERE warehouse_id=? AND address=?",wh,label).isEmpty());
        db.update("""
            INSERT INTO bh_cards(warehouse_id,location_id,goods_id,display_code,sequence_no,box_code,claim_id,override_reason,state)
            VALUES(?,?,?,?,?,?,?,?,'RESERVED')
            """,wh,location,goods,product,seq,label,claim,reason);
    }

    static void finish(JdbcTemplate db,long claim,boolean confirm){
        if(!confirm){
            db.update("UPDATE bh_cards SET state='CANCELLED',closed_at=NOW(6) WHERE claim_id=? AND state='RESERVED'",claim);
            return;
        }
        db.update("""
            UPDATE bh_cards c JOIN warehouse_locations l ON l.id=c.location_id
            SET c.state='ACTIVE',c.active_at=NOW(6),l.location_code=c.box_code,l.scan_code=c.box_code
            WHERE c.claim_id=? AND c.state='RESERVED'
            """,claim);
    }

    static void unmanaged(JdbcTemplate db,long location){
        if(!db.queryForList("SELECT location_id FROM bh_slots WHERE location_id=? FOR UPDATE",location).isEmpty())
            throw new IllegalArgumentException("请在备货箱管理中操作，固定地址禁止改写");
    }

    static void checkCodes(JdbcTemplate db,long wh,long level,String code,String scan){
        if(!db.queryForList("""
            SELECT z.location_id FROM bh_slots z JOIN warehouse_locations l ON l.id=z.location_id
            WHERE z.warehouse_id=? AND (z.address IN (?,?) OR l.level_id=?) FOR UPDATE
            """,wh,code,scan,level).isEmpty() || !db.queryForList("""
            SELECT id FROM bh_cards WHERE warehouse_id=? AND issued_code IN (?,?) FOR UPDATE
            """,wh,code,scan).isEmpty())throw new IllegalArgumentException("备货架层、固定地址或已发箱码不可复用");
    }
}
