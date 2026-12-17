package com.lue.erp.warehouse;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.math.*;
import java.util.*;

@RestController("warehouseExceptionController")
@RequestMapping("/api/warehouse-exceptions")
public class ExceptionController {
    private final JdbcTemplate db;
    private final AuthService auth;
    public ExceptionController(JdbcTemplate db,AuthService auth){this.db=db;this.auth=auth;}
    private static final Map<String,List<String>> ROUTES=Map.of(
        "GOODS",List.of("TT","CC","TG"),"PENDING",List.of("CC","TG","TT"),
        "SWAP",List.of("DS","CC"),"RETURN",List.of("PT"),"PT",List.of("DS","CC","TT"),
        "CC",List.of("TG","DS","TT"),"TG",List.of("SEND","CC"),"TT",List.of("SCRAP"));
    private static final String SOURCES="""
        SELECT 'BIN' kind,b.id origin,l.bin_use stage,b.warehouse_goods_id goods,b.location_id loc,
               l.location_code code,IF(l.bin_use='PENDING',b.pending_putaway_qty,b.available_qty) qty
        FROM warehouse_goods_location_balances b JOIN warehouse_location_policy l ON l.id=b.location_id
        WHERE b.warehouse_id=? AND l.bin_use IN ('GOODS','PENDING') AND l.status='ACTIVE'
        UNION ALL
        SELECT 'CASE',e.document_id,e.destination,d.warehouse_goods_id,d.target_location_id,e.target_code,e.remaining
        FROM exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id WHERE d.warehouse_id=?
        UNION ALL
        SELECT 'SWAP',d.id,'SWAP',d.warehouse_goods_id,NULL,CONCAT_WS(' / ',p.po_no,s.supplier_name,e.reference_no,e.tracking_no),
               d.quantity-COALESCE((SELECT SUM(o.quantity) FROM exception_actions a
                 JOIN warehouse_goods_stock_documents o ON o.id=a.document_id WHERE a.origin_kind='SWAP' AND a.origin_id=d.id),0)
        FROM warehouse_goods_stock_documents d JOIN exception_actions e ON e.document_id=d.id
        LEFT JOIN purchase_receipts r ON r.id=e.receipt_link LEFT JOIN purchase_orders p ON p.id=r.purchase_order_id
        LEFT JOIN suppliers s ON s.id=p.supplier_id
        WHERE d.warehouse_id=? AND e.destination='SEND' AND e.exchange_expected=TRUE
        UNION ALL
        SELECT 'ORDER',d.id,'RETURN',d.warehouse_goods_id,NULL,CONCAT(f.source_document_id,' / ',i.platform_sku),
               d.quantity-COALESCE((SELECT SUM(o.quantity) FROM exception_actions a
                 JOIN warehouse_goods_stock_documents o ON o.id=a.document_id WHERE a.origin_kind='ORDER' AND a.origin_id=d.id),0)
        FROM warehouse_goods_stock_documents d JOIN fulfillment_document_items i ON i.id=d.fulfillment_document_item_id
        JOIN fulfillment_dispatches x ON x.id=d.fulfillment_dispatch_id JOIN fulfillment_documents f ON f.id=x.document_id
        WHERE d.warehouse_id=? AND d.document_type='FULFILLMENT_OUTBOUND'
        """;
    private static final String TARGETS="""
        SELECT l.id,l.zone_code zone,l.location_code code,COALESCE(l.scan_code,l.location_code) scan,
            l.capacity_qty-COALESCE(SUM(b.available_qty+b.pending_putaway_qty+b.locked_qty+b.abnormal_qty),0) room,
            MIN(IF(b.available_qty+b.pending_putaway_qty+b.locked_qty+b.abnormal_qty>0,b.warehouse_goods_id,NULL)) occupied,
            MAX(IF(b.available_qty+b.pending_putaway_qty+b.locked_qty+b.abnormal_qty>0,b.warehouse_goods_id,NULL)) lastGoods
        FROM warehouse_location_policy l LEFT JOIN warehouse_goods_location_balances b ON b.location_id=l.id
        WHERE l.warehouse_id=? AND l.bin_use IN ('EXCEPTION','PENDING') AND l.status='ACTIVE'
        AND l.capacity_qty IS NOT NULL AND NOT EXISTS(SELECT 1 FROM warehouse_location_task_claims c
          WHERE c.location_id=l.id AND c.status='OPEN')
        GROUP BY l.id,l.zone_code,l.location_code,l.scan_code,l.capacity_qty ORDER BY l.location_code
        """;

    @GetMapping
    public ApiResponse<Map<String,Object>> list(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"warehouse.location_stock.view");
        long w=warehouseId;
        var history=db.queryForList("""
            SELECT e.document_id id,e.origin_kind kind,e.origin_id origin,e.destination zone,CONCAT_WS(' / ',p.po_no,e.source_code) sourceCode,
            e.target_code targetCode,e.reference_no ref,e.tracking_no tracking,e.exchange_expected exchangeExpected,
            CASE WHEN e.exchange_expected THEN d.quantity-COALESCE((SELECT SUM(o.quantity) FROM exception_actions a
                JOIN warehouse_goods_stock_documents o ON o.id=a.document_id WHERE a.origin_kind='SWAP' AND a.origin_id=d.id),0)
                ELSE e.remaining END remaining,d.quantity qty,d.reason,d.created_at createdAt,
            g.goods_code product,d.operator_id operatorId
            FROM exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id
            LEFT JOIN purchase_receipts r ON r.id=e.receipt_link LEFT JOIN purchase_orders p ON p.id=r.purchase_order_id
            JOIN warehouse_goods g ON g.id=d.warehouse_goods_id WHERE d.warehouse_id=? ORDER BY d.id DESC LIMIT 500
            """,w);
        var sources=db.queryForList("SELECT s.*,g.goods_code product,g.goods_name name FROM ("+SOURCES+
            ") s JOIN warehouse_goods g ON g.id=s.goods WHERE s.qty>0 ORDER BY s.kind,s.origin DESC",w,w,w,w);
        var wrong=db.queryForList("""
            SELECT a.id,a.batch_no batch,p.po_no po,s.supplier_name supplier,g.goods_code product,
                   a.location_code code,a.quantity qty,a.description,a.tracking_no tracking,a.returned_at returnedAt,
                   (SELECT GROUP_CONCAT(CONCAT(r.receipt_no,' × ',r.received_qty,' / ',l.tracking_no) ORDER BY r.id SEPARATOR '、')
                    FROM wrong_delivery_replacements l JOIN purchase_receipts r ON r.id=l.receipt_id WHERE l.wrong_id=a.id) replacements
            FROM wrong_deliveries a JOIN purchase_order_items i ON i.id=a.order_item_id
            JOIN purchase_orders p ON p.id=i.purchase_order_id JOIN suppliers s ON s.id=p.supplier_id
            JOIN warehouse_goods g ON g.id=i.warehouse_goods_id WHERE a.warehouse_id=? ORDER BY a.tracking_no IS NULL DESC,a.id DESC
            """,w);
        return ApiResponse.ok(Map.of("wrong",wrong,"sources",sources,"targets",db.queryForList(TARGETS,w),"history",history,"routes",ROUTES));
    }

    public record Action(long warehouseId,String kind,long origin,String destination,Long target,BigDecimal quantity,
                         String ref,String reason,String requestKey,String scan,String tracking,boolean exchange){
        public Action(long warehouseId,String kind,long origin,String destination,Long target,BigDecimal quantity,
                      String ref,String reason,String requestKey,String scan){
            this(warehouseId,kind,origin,destination,target,quantity,ref,reason,requestKey,scan,null,false);
        }
    }
    private static void check(boolean valid,String message){if(!valid)throw new IllegalArgumentException(message);}
    private static BigDecimal decimal(Object value){return new BigDecimal(value.toString());}
    private static long id(Object value){return ((Number)value).longValue();}

    @PostMapping @Transactional(isolation=Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> process(@RequestBody Action a,@AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"warehouse.location_stock.view");
        auth.requirePermission(user.id(),"warehouse.exceptions.process");
        long w=a.warehouseId();
        String zone=a.destination();
        boolean swap="SWAP".equals(a.kind()),send="SEND".equals(zone);
        if(swap)auth.requirePermission(user.id(),"warehouse.goods.receive");
        check(send||!a.exchange(),"仅退供寄出时可申请换货");
        String tracking=send||swap?Objects.toString(a.tracking(),"").trim():null;
        if(send||swap)check(!tracking.isEmpty()&&tracking.length()<=100,"请填写物流单号，最多 100 字");
        boolean external=swap||"ORDER".equals(a.kind()),exit="SEND".equals(zone)||"SCRAP".equals(zone);
        if(exit)auth.requirePermission(user.id(),"warehouse.goods.outbound");
        check(a.kind()!=null&&Set.of("BIN","ORDER","CASE","SWAP").contains(a.kind())&&zone!=null&&a.quantity()!=null&&a.requestKey()!=null&&a.requestKey().matches("[a-zA-Z0-9-]{8,90}"),"请检查处理单参数");
        BigDecimal q=a.quantity();
        BinCapacity.validate(q);
        check(a.reason()!=null&&!a.reason().isBlank()&&a.reason().length()<=500&&a.ref()!=null&&!a.ref().isBlank()&&a.ref().length()<=120,
            "请填写原因和来源单号，寄回时填写退货单号及物流单号");
        check(!db.queryForList("SELECT id FROM warehouses WHERE id=? AND status='ACTIVE' FOR UPDATE",w).isEmpty(),"仓库已停用");
        var prior=db.queryForList("""
            SELECT d.id FROM exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id
            WHERE e.request_key=? AND d.warehouse_id=? AND d.operator_id=? AND e.origin_kind=? AND e.origin_id=?
            AND e.destination=? AND d.target_location_id<=>? AND d.quantity=? AND e.reference_no=? AND d.reason=? AND e.tracking_no<=>? AND e.exchange_expected=?
            """,a.requestKey(),w,user.id(),a.kind(),a.origin(),zone,a.target(),q,a.ref(),a.reason(),tracking,a.exchange());
        if(!prior.isEmpty())return ApiResponse.ok(prior.get(0));
        check(db.queryForList("SELECT document_id FROM exception_actions WHERE request_key=?",a.requestKey()).isEmpty(),"请求内容已变化，请刷新");
        var rows=db.queryForList("SELECT * FROM ("+SOURCES+") s WHERE kind=? AND origin=?",w,w,w,w,a.kind(),a.origin());
        check(rows.size()==1,"来源已失效");
        var src=rows.get(0);
        String stage=src.get("stage").toString();
        check(ROUTES.getOrDefault(stage,List.of()).contains(zone)&&decimal(src.get("qty")).compareTo(q)>=0,"不允许的流转或来源数量不足");
        long goods=id(src.get("goods"));
        Long from=(Long)src.get("loc"),to=a.target();
        check(exit==(to==null),"请核对目标位置");
        db.queryForList("SELECT status,is_deleted FROM warehouse_goods WHERE id=? FOR UPDATE",goods);
        if("DS".equals(zone))check(!db.queryForList("SELECT id FROM warehouse_goods WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE",goods).isEmpty(),"停用货品不能转回待上架");
        String source=src.get("code").toString(),target=zone;
        if(from!=null){
            var locked=db.queryForList("""
                SELECT id FROM warehouse_location_policy WHERE warehouse_id=? AND id=? AND status='ACTIVE'
                AND location_code=? AND (bin_use=? OR (bin_use='EXCEPTION' AND zone_code=?)) FOR UPDATE
                """,w,from,source,stage,stage);
            check(!locked.isEmpty()&&db.queryForList("SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE",from).isEmpty(),"来源有未结任务或已变化");
        }
        if(to!=null){
            BinCapacity.requireRoom(db,w,to,q);
            var row=db.queryForList(TARGETS,w).stream().filter(r->id(r.get("id"))==to&&zone.equals(r.get("zone"))).findFirst()
                .orElseThrow(()->new IllegalArgumentException("目标区域、容量或任务已变化"));
            check("DS".equals(zone)||row.get("occupied")==null||(id(row.get("occupied"))==goods&&id(row.get("lastGoods"))==goods),"隔离箱禁止混放不同货品");
            target=row.get("code").toString();
            check(a.scan()==null||a.scan().isBlank()||row.get("scan").equals(a.scan().trim()),"目标扫码不符");
        }
        var costs=db.queryForList("SELECT * FROM warehouse_goods_costs WHERE warehouse_id=? AND warehouse_goods_id=? FOR UPDATE",w,goods);
        check(!costs.isEmpty()&&"ACTUAL".equals(costs.get(0).get("cost_status")),"请先核定货品成本");
        var cost=costs.get(0);
        BigDecimal qty=decimal(cost.get("quantity")),total=decimal(cost.get("total_cost")),unit=decimal(cost.get("average_unit_cost"));
        BigDecimal actual=db.queryForObject("SELECT COALESCE(SUM(available_qty+locked_qty+pending_putaway_qty+abnormal_qty),0) FROM warehouse_goods_location_balances WHERE warehouse_id=? AND warehouse_goods_id=?",BigDecimal.class,w,goods);
        check(qty.compareTo(actual)==0,"成本数量与库存不一致");
        BigDecimal amount=unit.multiply(q).setScale(4,RoundingMode.HALF_UP);
        if(external||exit){
            if(external){
                var original=db.queryForMap("SELECT quantity,unit_cost_snapshot,cost_amount_snapshot FROM warehouse_goods_stock_documents WHERE id=?",a.origin());
                unit=decimal(original.get("unit_cost_snapshot"));
                BigDecimal returned=db.queryForObject("SELECT COALESCE(SUM(d.cost_amount_snapshot),0) FROM exception_actions e JOIN warehouse_goods_stock_documents d ON d.id=e.document_id WHERE e.origin_kind=? AND e.origin_id=?",BigDecimal.class,a.kind(),a.origin());
                BigDecimal left=decimal(original.get("cost_amount_snapshot")).subtract(returned);
                amount=q.compareTo(decimal(src.get("qty")))==0?left:unit.multiply(q).setScale(4,RoundingMode.HALF_UP).min(left);
            }else{
                check(qty.compareTo(q)>=0,"仓库总量不足");
                amount=qty.compareTo(q)==0?total:amount.min(total);
            }
            BigDecimal next=external?qty.add(q):qty.subtract(q),value=external?total.add(amount):total.subtract(amount);
            check(next.signum()>=0&&value.signum()>=0&&(next.signum()!=0||value.signum()==0),"请先处理负库存和成本差异");
            db.update("UPDATE warehouse_goods_costs SET quantity=?,total_cost=?,average_unit_cost=? WHERE warehouse_id=? AND warehouse_goods_id=?",
                next,value,next.signum()==0?unit:value.divide(next,6,RoundingMode.HALF_UP),w,goods);
        }
        db.update("""
            INSERT INTO warehouse_goods_stock_documents(document_type,warehouse_id,warehouse_goods_id,source_location_id,target_location_id,
            reason,quantity,unit_cost_snapshot,cost_amount_snapshot,operator_id) VALUES('EXCEPTION',?,?,?,?,?,?,?,?,?)
            """,w,goods,from,to,a.reason(),q,unit,amount,user.id());
        long doc=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        if("CASE".equals(a.kind()))check(db.update("UPDATE exception_actions SET remaining=remaining-? WHERE document_id=? AND remaining>=?",q,a.origin(),q)==1,"该批次余量不足");
        db.update("""
            INSERT INTO exception_actions(document_id,request_key,origin_kind,origin_id,destination,source_code,target_code,reference_no,remaining)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,doc,a.requestKey(),a.kind(),a.origin(),zone,source,target,a.ref(),exit||"DS".equals(zone)?BigDecimal.ZERO:q);
        Long link=null;
        if(swap||"CASE".equals(a.kind()))
            link=db.queryForObject("SELECT receipt_link FROM exception_actions WHERE document_id=?",Long.class,a.origin());
        if(send||swap||link!=null)
            db.update("UPDATE exception_actions SET tracking_no=?,exchange_expected=?,receipt_link=? WHERE document_id=?",tracking,a.exchange(),link,doc);
        if(from!=null)flow(doc,w,goods,from,stage,q.negate(),unit,amount.negate(),user.id());
        if(to!=null)flow(doc,w,goods,to,zone,q,unit,amount,user.id());
        return ApiResponse.ok(Map.of("id",doc));
    }

    private void flow(long doc,long w,long goods,long loc,String stage,BigDecimal delta,BigDecimal unit,BigDecimal amount,long uid){
        db.update("INSERT IGNORE INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status) VALUES(?,?,?,'LOCATED')",w,goods,loc);
        var b=db.queryForMap("SELECT * FROM warehouse_goods_location_balances WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? FOR UPDATE",w,goods,loc);
        BigDecimal av=decimal(b.get("available_qty")),pending=decimal(b.get("pending_putaway_qty")),bad=decimal(b.get("abnormal_qty"));
        BigDecimal da="GOODS".equals(stage)?delta:BigDecimal.ZERO;
        BigDecimal dp=Set.of("PENDING","DS").contains(stage)?delta:BigDecimal.ZERO;
        BigDecimal dx=delta.subtract(da).subtract(dp);
        check(av.add(da).signum()>=0&&pending.add(dp).signum()>=0&&bad.add(dx).signum()>=0,"来源数量已变化，请刷新");
        db.update("UPDATE warehouse_goods_location_balances SET available_qty=?,pending_putaway_qty=?,abnormal_qty=? WHERE id=?",av.add(da),pending.add(dp),bad.add(dx),b.get("id"));
        db.update("""
            INSERT INTO warehouse_goods_stock_flows(document_id,warehouse_id,warehouse_goods_id,location_id,flow_type,available_delta,
            pending_putaway_delta,abnormal_delta,available_before,available_after,pending_before,pending_after,unit_cost_snapshot,cost_amount_snapshot,operator_id)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,doc,w,goods,loc,delta.signum()>0?"EXCEPTION_IN":"EXCEPTION_OUT",da,dp,dx,av,av.add(da),pending,pending.add(dp),unit,amount,uid);
    }
}
