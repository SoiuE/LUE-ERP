package com.lue.erp.warehouse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/goods-procurement")
public class GoodsProcurementController {
    private static final BigDecimal ZERO = new BigDecimal("0.0000");
    private final JdbcTemplate db;
    private final AuthService auth;
    private final ObjectMapper json;

    public GoodsProcurementController(JdbcTemplate db, AuthService auth, ObjectMapper json) {
        this.db=db; this.auth=auth; this.json=json;
    }

    @GetMapping("/lookups")
    public ApiResponse<Map<String,Object>> lookups(@AuthenticationPrincipal AuthUser user) {
        view(user);
        return ApiResponse.ok(Map.of(
            "suppliers",db.queryForList("SELECT id,supplier_name supplierName FROM suppliers WHERE status='ACTIVE' AND is_deleted=FALSE ORDER BY supplier_name"),
            "goods",db.queryForList("SELECT id,goods_code goodsCode,goods_name goodsName,specification,unit,reference_purchase_price referencePrice FROM warehouse_goods g WHERE status='ACTIVE' AND is_deleted=FALSE AND NOT EXISTS(SELECT 1 FROM goods_retirements r WHERE r.live_goods=g.id) ORDER BY goods_code LIMIT 1000"),
            "warehouses",db.queryForList("SELECT id,warehouse_code warehouseCode,warehouse_name warehouseName FROM warehouses WHERE status='ACTIVE' ORDER BY warehouse_code")));
    }

    @GetMapping("/locations")
    public ApiResponse<Map<String,Object>> locations(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user) {
        view(user);
        return ApiResponse.ok(Map.of("items",db.queryForList("SELECT id,location_code locationCode,location_type locationType FROM warehouse_location_policy WHERE warehouse_id=? AND status='ACTIVE' AND bin_use IN ('PENDING','GOODS') ORDER BY location_code",warehouseId)));
    }

    @GetMapping("/receipt-locations")
    public ApiResponse<Map<String,Object>> receiptLocations(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user) {
        view(user);
        List<Map<String,Object>> locations=db.queryForList("""
            SELECT l.id,l.location_code locationCode,l.location_type locationType,l.zone_code zoneCode,
              z.category slotCategory,z.first_no firstNo,z.last_no lastNo,k.goods_id cardGoodsId,
              l.capacity_qty-COALESCE(u.usedQty,0) room,
              (SELECT MIN(a.warehouse_goods_id) FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.status='ACTIVE') assignedGoodsId,
              (SELECT COUNT(*) FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.status='ACTIVE') assignmentCount,
              (SELECT COUNT(*) FROM warehouse_goods_location_balances b WHERE b.warehouse_id=l.warehouse_id AND b.location_id=l.id AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.pending_putaway_qty<>0 OR b.abnormal_qty<>0)) occupiedRows,
              (SELECT COUNT(*) FROM warehouse_location_task_claims t WHERE t.warehouse_id=l.warehouse_id AND t.location_id=l.id AND t.status='OPEN') openTasks
            FROM warehouse_location_policy l JOIN warehouses w ON w.id=l.warehouse_id
            LEFT JOIN bh_slots z ON z.location_id=l.id
            LEFT JOIN bh_cards k ON k.live_location=l.id
            LEFT JOIN (SELECT location_id,SUM(GREATEST(available_qty,0)+locked_qty+pending_putaway_qty+abnormal_qty) usedQty
                       FROM warehouse_goods_location_balances GROUP BY location_id) u ON u.location_id=l.id
            WHERE l.warehouse_id=? AND w.status='ACTIVE' AND l.status='ACTIVE'
              AND l.bin_use IN ('PENDING','GOODS')
              AND (k.id IS NULL OR k.state='ACTIVE')
              AND NOT EXISTS(SELECT 1 FROM warehouse_location_task_claims c WHERE c.location_id=l.id
                AND c.status='OPEN' AND c.task_type IN ('SPLIT','WRONG','EXCEPTION'))
            ORDER BY l.location_code
            """,warehouseId);
        return ApiResponse.ok(Map.of("items",locations));
    }

    @GetMapping("/putaway-locations")
    public ApiResponse<Map<String,Object>> putawayLocations(@RequestParam long warehouseId,@RequestParam long goodsId,@AuthenticationPrincipal AuthUser user) {
        view(user);
        exists("SELECT COUNT(*) FROM warehouses WHERE id=? AND status='ACTIVE'",warehouseId,"仓库不存在或已停用");
        exists("SELECT COUNT(*) FROM warehouse_goods WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE",goodsId,"货品不存在或已停用");
        List<Map<String,Object>> locations=db.queryForList("""
            SELECT l.id,l.location_code locationCode,l.location_type locationType,
              (SELECT MIN(a.warehouse_goods_id) FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.status='ACTIVE') assignedGoodsId,
              (SELECT COUNT(*) FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.status='ACTIVE') assignmentCount,
              (SELECT COUNT(*) FROM warehouse_goods_location_balances b WHERE b.warehouse_id=l.warehouse_id AND b.location_id=l.id AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.pending_putaway_qty<>0 OR b.abnormal_qty<>0)) occupiedRows,
              (SELECT COUNT(*) FROM warehouse_location_task_claims t WHERE t.warehouse_id=l.warehouse_id AND t.location_id=l.id AND t.status='OPEN') openTasks,
              EXISTS(SELECT 1 FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.warehouse_goods_id=? AND a.status='ACTIVE') boundToGoods
            FROM warehouse_location_policy l JOIN warehouses w ON w.id=l.warehouse_id
            WHERE l.warehouse_id=? AND w.status='ACTIVE' AND l.status='ACTIVE'
              AND l.bin_use='GOODS'
              AND (NOT EXISTS(SELECT 1 FROM bh_slots z WHERE z.location_id=l.id)
                   OR EXISTS(SELECT 1 FROM bh_cards k WHERE k.live_location=l.id AND k.state='ACTIVE'))
              AND (
                EXISTS(SELECT 1 FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.warehouse_goods_id=? AND a.status='ACTIVE')
                OR (
                  NOT EXISTS(SELECT 1 FROM warehouse_goods_location_assignments a WHERE a.warehouse_id=l.warehouse_id AND a.location_id=l.id AND a.status='ACTIVE')
                  AND NOT EXISTS(SELECT 1 FROM warehouse_goods_location_balances b WHERE b.warehouse_id=l.warehouse_id AND b.location_id=l.id AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.pending_putaway_qty<>0 OR b.abnormal_qty<>0))
                  AND NOT EXISTS(SELECT 1 FROM warehouse_location_task_claims t WHERE t.warehouse_id=l.warehouse_id AND t.location_id=l.id AND t.status='OPEN')
                )
              )
            ORDER BY boundToGoods DESC,l.location_code
            """,goodsId,warehouseId,goodsId);
        return ApiResponse.ok(Map.of("items",locations));
    }

    @GetMapping("/purchases")
    public ApiResponse<Map<String,Object>> purchases(@AuthenticationPrincipal AuthUser user) {
        view(user);
        return ApiResponse.ok(Map.of("items",db.queryForList("SELECT p.id,p.po_no poNo,p.status,p.warehouse_id warehouseId,w.warehouse_name warehouseName,p.tracking_no trackingNo,p.order_no orderNo,p.expected_arrival_date expectedArrivalDate,s.supplier_name supplierName,p.created_at createdAt FROM purchase_orders p JOIN suppliers s ON s.id=p.supplier_id LEFT JOIN warehouses w ON w.id=p.warehouse_id WHERE EXISTS (SELECT 1 FROM purchase_order_items i WHERE i.purchase_order_id=p.id AND i.warehouse_goods_id IS NOT NULL) ORDER BY p.id DESC LIMIT 200")));
    }

    @GetMapping("/purchases/{id}")
    public ApiResponse<Map<String,Object>> purchase(@PathVariable long id,@AuthenticationPrincipal AuthUser user) {
        view(user);
        Map<String,Object> result=db.queryForMap("SELECT p.id,p.po_no poNo,p.status,p.warehouse_id warehouseId,w.warehouse_name warehouseName,p.tracking_no trackingNo,p.order_no orderNo,p.expected_arrival_date expectedArrivalDate,p.note,p.created_at createdAt,s.supplier_name supplierName FROM purchase_orders p JOIN suppliers s ON s.id=p.supplier_id LEFT JOIN warehouses w ON w.id=p.warehouse_id WHERE p.id=?",id);
        List<Map<String,Object>> lines=db.queryForList("SELECT i.id,i.warehouse_goods_id goodsId,g.goods_code goodsCode,COALESCE((SELECT display_code FROM goods_code_issues WHERE goods_id=g.id),g.goods_code) receiptCode,g.goods_name goodsName,g.specification,g.unit,i.ordered_qty orderedQty,i.confirmed_qty confirmedQty,i.received_qty receivedQty,i.unit_price suggestedPrice,i.total_amount totalAmount FROM purchase_order_items i JOIN warehouse_goods g ON g.id=i.warehouse_goods_id WHERE i.purchase_order_id=? ORDER BY i.id",id);
        if(lines.isEmpty())throw new IllegalArgumentException("不是仓库货品采购单");
        if(auth.hasPermission(user.id(),"selection.view")&&auth.hasPermission(user.id(),"warehouse.goods.purchase")){
            var snapshots=new HashMap<Long,Map<String,Object>>();
            for(var entry:db.queryForList("""
                SELECT x.item_id itemId,x.candidate_id sourceId,x.source_url url,x.specification,x.quoted_price quote,
                       x.purchase_unit unit,x.pieces,x.piece_unit pieceUnit
                FROM purchase_item_sources x JOIN purchase_order_items i ON i.id=x.item_id WHERE i.purchase_order_id=?
                """,id))snapshots.put(id(entry,"itemId"),entry);
            for(var line:lines)line.put("source",snapshots.get(id(line,"id")));
        }
        var fees=db.queryForList("SELECT freight,extra,basis FROM purchase_charges WHERE order_id=?",id);
        if(!fees.isEmpty()){
            result.put("charges",fees.get(0));
            var amounts=db.queryForList("""
                SELECT l.item_id itemId,l.weight_g weightG,l.allocated,COALESCE(SUM(c.applied),0) applied,
                       COALESCE(SUM(ROUND(r.received_qty*r.actual_unit_price,4)+c.applied),0) landed
                FROM purchase_charge_lines l JOIN purchase_order_items i ON i.id=l.item_id
                LEFT JOIN purchase_receipts r ON r.purchase_order_item_id=i.id
                LEFT JOIN receipt_charges c ON c.receipt_id=r.id
                WHERE i.purchase_order_id=? GROUP BY l.item_id,l.weight_g,l.allocated
                """,id);
            var byItem=new HashMap<Long,Map<String,Object>>();
            for(var row:amounts)byItem.put(id(row,"itemId"),row);
            for(var line:lines)line.put("charge",byItem.get(id(line,"id")));
        }
        result.put("items",lines);return ApiResponse.ok(result);
    }

    private static final String SOURCES="""
        SELECT c.id,c.source_url url,c.title,c.specification,c.purchase_price quote,g.unit,
               NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.weightG')),'null') weightG,
               ss.supplier_id supplierId,s.supplier_name supplierName,COALESCE(ss.revision,0) bindingRevision,
               IF(ss.supplier_id IS NULL OR (s.status='ACTIVE' AND s.is_deleted=FALSE),1,0) supplierEnabled,
               CAST(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.pieces')),'null') AS UNSIGNED) pieces,
               JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.pieceUnit')) pieceUnit,
               NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.unit')),'') recordedUnit
        FROM selection_candidates c JOIN warehouse_goods g ON g.id=c.goods_id
        LEFT JOIN source_suppliers ss ON ss.candidate_id=c.id LEFT JOIN suppliers s ON s.id=ss.supplier_id
        WHERE c.goods_id=? AND c.status='APPROVED' AND g.status='ACTIVE' AND g.is_deleted=FALSE
          AND c.purchase_price>0 AND NOT EXISTS(SELECT 1 FROM goods_retirements r WHERE r.live_goods=g.id)
          AND COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.packing,'$.unit')),''),g.unit)=g.unit
        """;

    @GetMapping("/goods/{goods}/sources")
    public ApiResponse<Map<String,Object>> sources(@PathVariable long goods,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.purchase");
        require(user,"selection.view");
        var sources=db.queryForList(SOURCES+" ORDER BY c.updated_at DESC,c.id DESC",goods);
        for(var source:sources){
            if(source.get("pieces")!=null&&dec(source.get("pieces")).signum()>0)
                source.put("perHundred",dec(source.get("quote")).movePointRight(2)
                        .divide(dec(source.get("pieces")),6,RoundingMode.HALF_UP));
        }
        var history=db.queryForList("""
            SELECT r.received_at receivedAt,p.po_no poNo,s.supplier_name supplierName,
                   r.received_qty quantity,r.actual_unit_price price,x.candidate_id sourceId,x.purchase_unit unit
            FROM purchase_receipts r JOIN purchase_orders p ON p.id=r.purchase_order_id
            JOIN suppliers s ON s.id=p.supplier_id LEFT JOIN purchase_item_sources x ON x.item_id=r.purchase_order_item_id
            WHERE r.warehouse_goods_id=? AND r.received_qty>0 AND r.actual_unit_price IS NOT NULL
            ORDER BY r.received_at DESC,r.id DESC LIMIT 10
            """,goods);
        return ApiResponse.ok(Map.of("sources",sources,"history",history));
    }

    public record Binding(Long revision,Long supplierId) {}

    @PostMapping("/goods/{goods}/sources/{candidate}/supplier") @Transactional
    public ApiResponse<Long> bindSupplier(@PathVariable long goods,@PathVariable long candidate,
            @RequestBody Binding input,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.purchase");
        require(user,"selection.view");
        require(user,"purchase.source.bind");
        if(input.supplierId()!=null&&db.queryForList("""
            SELECT id FROM suppliers WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE FOR UPDATE
            """,input.supplierId()).isEmpty())throw new IllegalArgumentException("供应商不存在或已停用");
        var rows=db.queryForList(SOURCES+" AND c.id=? FOR UPDATE",goods,candidate);
        if(rows.size()!=1)throw new IllegalArgumentException("此货品的采购来源已不可用");
        var row=rows.get(0);
        long revision=((Number)row.get("bindingRevision")).longValue();
        if(!Objects.equals(input.revision(),revision))throw new IllegalArgumentException("供应商绑定已变化，请重开来源列表");
        if(Objects.equals(input.supplierId(),row.get("supplierId")))return ApiResponse.ok(revision);
        long next=revision+1;
        if(revision==0)
            db.update("INSERT INTO source_suppliers(candidate_id,supplier_id,revision) VALUES (?,?,?)",candidate,input.supplierId(),next);
        else if(db.update("UPDATE source_suppliers SET supplier_id=?,revision=? WHERE candidate_id=? AND revision=?",
                input.supplierId(),next,candidate,revision)!=1)
            throw new IllegalArgumentException("供应商绑定已变化，请重开来源列表");
        db.update("INSERT INTO source_supplier_history(candidate_id,revision,supplier_id,changed_by) VALUES (?,?,?,?)",
                candidate,next,input.supplierId(),user.id());
        return ApiResponse.ok(next);
    }

    private void saveSource(long item,long goods,long supplier,Map<String,Object> line,AuthUser user){
        if(line.get("sourceId")==null)return;
        require(user,"selection.view");
        var rows=db.queryForList(SOURCES+" AND c.id=? FOR UPDATE",goods,id(line,"sourceId"));
        if(rows.size()!=1)throw new IllegalArgumentException("来源与货品或采购单位不符，请重新选择");
        var src=rows.get(0);
        long revision=((Number)src.get("bindingRevision")).longValue();
        if(!Long.toString(revision).equals(String.valueOf(line.getOrDefault("bindingRevision",0))))
            throw new IllegalArgumentException("采购来源的供应商已变更，请重新选择来源");
        if(src.get("supplierId")!=null&&(id(src,"supplierId")!=supplier||((Number)src.get("supplierEnabled")).intValue()!=1))
            throw new IllegalArgumentException("来源绑定的供应商已停用或与采购单不一致，请按供应商分单");
        if(qty(line,"sourceQuote",true).compareTo(dec(src.get("quote")))!=0||!Objects.equals(line.get("sourceUnit"),src.get("unit")))
            throw new IllegalArgumentException("来源报价或单位已变化，请重新选择");
        db.update("""
            INSERT INTO purchase_item_sources(item_id,candidate_id,source_url,specification,quoted_price,purchase_unit,pieces,piece_unit)
            VALUES (?,?,?,?,?,?,?,?)
            """,item,src.get("id"),src.get("url"),src.get("specification"),src.get("quote"),src.get("unit"),src.get("pieces"),src.get("pieceUnit"));
    }

    private void saveCharges(long order,Map<String,Object> body){
        BigDecimal freight=body.get("freight")==null?ZERO:qty(body,"freight",false);
        BigDecimal extra=body.get("extra")==null?ZERO:qty(body,"extra",false);
        if(freight.add(extra).signum()==0)return;
        String basis=Objects.toString(body.get("basis"),"VALUE");
        if(!Set.of("VALUE","QUANTITY","WEIGHT").contains(basis))throw new IllegalArgumentException("分摊方式无效");
        db.update("INSERT INTO purchase_charges(order_id,freight,extra,basis) VALUES (?,?,?,?)",order,freight,extra,basis);
        for(var row:lines(body,"items")){
            BigDecimal weight="WEIGHT".equals(basis)?qty(row,"weightG",true):null;
            if(weight!=null&&(weight.stripTrailingZeros().scale()>3||weight.compareTo(BigDecimal.valueOf(1000000))>0))
                throw new IllegalArgumentException("单份重量须为正，最多三位小数且不超过 1000000 克");
            db.update("""
                INSERT INTO purchase_charge_lines(item_id,weight_g)
                SELECT id,? FROM purchase_order_items WHERE purchase_order_id=? AND warehouse_goods_id=?
                """,weight,order,id(row,"goodsId"));
        }
        allocateCharges(order,false);
    }

    private void allocateCharges(long order,boolean confirmed){
        var charges=db.queryForList("SELECT freight+extra amount,basis FROM purchase_charges WHERE order_id=? FOR UPDATE",order);
        if(charges.isEmpty())return;
        var charge=charges.get(0);
        var rows=db.queryForList("""
            SELECT i.id,i.ordered_qty,i.confirmed_qty,i.unit_price,l.weight_g
            FROM purchase_order_items i JOIN purchase_charge_lines l ON l.item_id=i.id
            WHERE i.purchase_order_id=? ORDER BY i.id FOR UPDATE
            """,order);
        var bases=new ArrayList<BigDecimal>();
        BigDecimal total=ZERO;
        for(var row:rows){
            BigDecimal quantity=dec(row.get(confirmed?"confirmed_qty":"ordered_qty"));
            BigDecimal factor=switch(charge.get("basis").toString()){
                case "VALUE" -> dec(row.get("unit_price"));
                case "WEIGHT" -> dec(row.get("weight_g"));
                default -> BigDecimal.ONE;
            };
            bases.add(quantity.multiply(factor));
            total=total.add(quantity.multiply(factor));
        }
        if(total.signum()<=0)throw new IllegalArgumentException("费用分摊基数为零，请核对数量、下单价及分摊方式");
        BigDecimal accrued=ZERO,previous=ZERO;
        for(int n=0;n<rows.size();n++){
            accrued=accrued.add(bases.get(n));
            BigDecimal next=dec(charge.get("amount")).multiply(accrued).divide(total,4,RoundingMode.HALF_UP);
            db.update("UPDATE purchase_charge_lines SET allocated=? WHERE item_id=?",next.subtract(previous),rows.get(n).get("id"));
            previous=next;
        }
    }

    // Cumulative rounding leaves the final installment with exactly the outstanding balance.
    static BigDecimal installment(BigDecimal allocation,BigDecimal confirmed,BigDecimal received,BigDecimal arriving){
        if(confirmed.signum()<=0||received.compareTo(confirmed)>=0)return ZERO;
        return allocation.multiply(received.add(arriving).min(confirmed)).divide(confirmed,4,RoundingMode.HALF_UP)
                .subtract(allocation.multiply(received).divide(confirmed,4,RoundingMode.HALF_UP));
    }

    @PostMapping("/purchases") @Transactional
    public ApiResponse<Map<String,Object>> create(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.purchase");
        Map<String,Object> prior=begin("CREATE",body,user);if(prior!=null)return ApiResponse.ok(prior);
        long supplier=id(body,"supplierId"),warehouse=id(body,"warehouseId");exists("SELECT COUNT(*) FROM suppliers WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE",supplier,"供应商已停用或不存在");exists("SELECT COUNT(*) FROM warehouses WHERE id=? AND status='ACTIVE'",warehouse,"仓库不存在或已停用");
        List<Map<String,Object>> lines=lines(body,"items");if(lines.isEmpty())throw new IllegalArgumentException("请添加采购货品");
        String no=nextCode("PURCHASE_ORDER","PO");
        db.update("INSERT INTO purchase_orders(po_no,supplier_id,warehouse_id,tracking_no,order_no,expected_arrival_date,note,created_by) VALUES (?,?,?,?,?,?,?,?)",no,supplier,warehouse,body.get("trackingNo"),body.get("orderNo"),blank(body.get("expectedArrivalDate"))?null:body.get("expectedArrivalDate"),body.get("note"),user.id());
        long purchaseId=lastId();Set<Long> seen=new HashSet<>();
        for(Map<String,Object> line:lines){long goods=id(line,"goodsId");ExceptionController.requireTrading(db,goods);if(!seen.add(goods))throw new IllegalArgumentException("同一货品请合并为一行");exists("SELECT COUNT(*) FROM warehouse_goods WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE",goods,"货品不存在或已停用");BigDecimal qty=qty(line,"quantity",true),price=qty(line,"suggestedPrice",false);db.update("INSERT INTO purchase_order_items(purchase_order_id,warehouse_goods_id,ordered_qty,unit_price,total_amount,note) VALUES (?,?,?,?,?,?)",purchaseId,goods,qty,price,qty.multiply(price).setScale(4,RoundingMode.HALF_UP),line.get("note"));
            saveSource(lastId(),goods,supplier,line,user);
        }
        saveCharges(purchaseId,body);
        Map<String,Object> result=Map.of("id",purchaseId,"poNo",no);finish("CREATE",body,purchaseId,result);return ApiResponse.ok(result);
    }

    @PostMapping("/purchases/{id}/confirm") @Transactional
    public ApiResponse<Map<String,Object>> confirm(@PathVariable long id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.purchase");Map<String,Object> request=new HashMap<>(body);request.put("_purchaseId",id);Map<String,Object> prior=begin("CONFIRM",request,user);if(prior!=null)return ApiResponse.ok(prior);
        String status=orderStatus(id);if(!Set.of("DRAFT","CONFIRMED","PARTIALLY_RECEIVED").contains(status))throw new IllegalArgumentException("当前采购单不可确认");
        List<Map<String,Object>> rows=lines(body,"items");if(rows.isEmpty())throw new IllegalArgumentException("请填写确认数量");
        boolean locked="PARTIALLY_RECEIVED".equals(status)&&!db.queryForList(
                "SELECT order_id FROM purchase_charges WHERE order_id=? FOR UPDATE",id).isEmpty();
        for(Map<String,Object> row:rows){long item=id(row,"itemId");Map<String,Object> old=item(id,item);BigDecimal confirmed=qty(row,"confirmedQty",false);if(locked&&confirmed.compareTo(dec(old.get("confirmedQty")))!=0)
                throw new IllegalArgumentException("费用已部分入账，不能修改确认数量");
            if(confirmed.compareTo(dec(old.get("receivedQty")))<0)throw new IllegalArgumentException("确认量不能小于已收量");if(confirmed.compareTo(dec(old.get("orderedQty")))>0&&blank(row.get("reason")))throw new IllegalArgumentException("超量确认必须填写原因");db.update("UPDATE purchase_order_items SET confirmed_qty=? WHERE id=?",confirmed,item);}
        if(!locked)allocateCharges(id,true);
        db.update("UPDATE purchase_orders SET status=?,confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP WHERE id=?","PARTIALLY_RECEIVED".equals(status)?status:"CONFIRMED",user.id(),id);
        Map<String,Object> result=Map.of("confirmed",true);finish("CONFIRM",request,id,result);return ApiResponse.ok(result);
    }

    @PostMapping("/purchases/{id}/receipts") @Transactional
    public ApiResponse<Map<String,Object>> receive(@PathVariable long id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.receive");Map<String,Object> request=new HashMap<>(body);request.put("_purchaseId",id);Map<String,Object> prior=begin("RECEIVE",request,user);if(prior!=null)return ApiResponse.ok(prior);
        String status=orderStatus(id);if(!Set.of("CONFIRMED","PARTIALLY_RECEIVED").contains(status))throw new IllegalArgumentException("请先确认采购单");
        List<Map<String,Object>> lines=body.get("items") instanceof List<?>?lines(body,"items"):List.of(body);if(lines.isEmpty())throw new IllegalArgumentException("请选择待收货采购明细");
        if(Boolean.TRUE.equals(body.get("receiveAll"))){
            List<Map<String,Object>> pending=db.queryForList("SELECT id,confirmed_qty-received_qty remaining FROM purchase_order_items WHERE purchase_order_id=? AND warehouse_goods_id IS NOT NULL AND confirmed_qty>received_qty FOR UPDATE",id);
            Set<Long> ids=new HashSet<>();for(Map<String,Object> row:lines)ids.add(id(row,"itemId"));
            if(ids.size()!=pending.size()||ids.size()!=lines.size())throw new IllegalArgumentException("采购单待收明细已变化，请刷新后重新确认全部收货");
            for(Map<String,Object> row:pending){long lineId=((Number)row.get("id")).longValue();Map<String,Object> selected=lines.stream().filter(x->id(x,"itemId")==lineId).findFirst().orElseThrow(()->new IllegalArgumentException("全部收货必须包含所有待收货明细"));if(qty(selected,"quantity",true).compareTo(dec(row.get("remaining")))!=0)throw new IllegalArgumentException("采购单待收数量已变化，请刷新后重新确认全部收货");}
        }
        Set<Long> seen=new HashSet<>();List<Map<String,Object>> received=new ArrayList<>();List<String> receiptNos=new ArrayList<>();
        for(Map<String,Object> line:lines){long itemId=id(line,"itemId");if(!seen.add(itemId))throw new IllegalArgumentException("同一采购明细不能重复提交");Map<String,Object> result=receiveLine(id,itemId,body,line,user);received.add(result);receiptNos.add(String.valueOf(result.get("receiptNo")));}
        Integer remaining=db.queryForObject("SELECT COUNT(*) FROM purchase_order_items WHERE purchase_order_id=? AND received_qty<confirmed_qty",Integer.class,id);
        boolean counted=received.stream().anyMatch(row->dec(row.get("quantity")).signum()>0);
        String next=!counted?status:remaining!=null&&remaining==0?"RECEIVED":"PARTIALLY_RECEIVED";
        db.update("UPDATE purchase_orders SET status=? WHERE id=?",next,id);
        Map<String,Object> result=Map.of("receiptNos",receiptNos,"items",received,"status",next);
        receivingAudit(user,"purchase.receipt.confirm","purchase_order",id,Map.of("request",request,"result",result));
        finish("RECEIVE",request,id,result);return ApiResponse.ok(result);
    }

    private long qualityBin(long wh,long goods,String zone,long loc,BigDecimal amount){
        BinCapacity.requireRoom(db,wh,loc,amount);
        var rows=db.queryForList("""
            SELECT id FROM warehouse_location_policy WHERE warehouse_id=? AND id=? AND zone_code=?
            AND status='ACTIVE' AND bin_use='EXCEPTION' AND capacity_qty IS NOT NULL FOR UPDATE
            """,wh,loc,zone);
        if(rows.isEmpty()||!db.queryForList("SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE",loc).isEmpty()
            ||!db.queryForList("""
                SELECT id FROM warehouse_goods_location_balances WHERE location_id=? AND
                (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR (abnormal_qty<>0 AND warehouse_goods_id<>?)) FOR UPDATE
                """,loc,goods).isEmpty())
            throw new IllegalArgumentException(zone+" 库位不符、已有其他货品或未设置容量，请刷新");
        return loc;
    }

    @GetMapping("/quality-bins")
    public ApiResponse<Map<String,Object>> qualityBins(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.receive");require(user,"warehouse.exceptions.process");
        var returned=db.queryForList("""
            SELECT a.id,a.order_item_id itemId,a.batch_no batch,a.tracking_no tracking,
                   a.quantity-COALESCE(SUM(r.received_qty),0) outstanding
            FROM wrong_deliveries a LEFT JOIN wrong_delivery_replacements l ON l.wrong_id=a.id
            LEFT JOIN purchase_receipts r ON r.id=l.receipt_id
            WHERE a.warehouse_id=? AND a.returned_at IS NOT NULL
            GROUP BY a.id,a.order_item_id,a.batch_no,a.tracking_no,a.quantity HAVING outstanding>0 ORDER BY a.id
            """,warehouseId);
        return ApiResponse.ok(Map.of("returned",returned,"items",db.queryForList("""
            SELECT l.id,l.location_code code,l.zone_code zone,l.capacity_qty-COALESCE(SUM(b.abnormal_qty),0) room,
            MAX(IF(b.abnormal_qty>0,b.warehouse_goods_id,NULL)) occupied
            FROM warehouse_location_policy l LEFT JOIN warehouse_goods_location_balances b ON b.location_id=l.id
            WHERE l.warehouse_id=? AND l.status='ACTIVE' AND l.zone_code IN ('CC','TG') AND l.bin_use='EXCEPTION'
            AND l.capacity_qty IS NOT NULL AND NOT EXISTS(SELECT 1 FROM warehouse_location_task_claims c WHERE c.location_id=l.id AND c.status='OPEN')
            GROUP BY l.id,l.location_code,l.zone_code,l.capacity_qty ORDER BY l.location_code
            """,warehouseId)));
    }

    private void defectReceipt(long wh,long goods,long loc,BigDecimal qty,BigDecimal price,BigDecimal value,
                               long receiptId,String no,String reason,AuthUser user){
        qualityBin(wh,goods,"CC",loc,qty);
        long doc=document("RECEIPT",wh,goods,receiptId,null,loc,qty,price,value,user.id());
        db.update("UPDATE warehouse_goods_stock_documents SET reason=? WHERE id=?",reason,doc);
        db.update("""
            INSERT INTO exception_actions(document_id,request_key,origin_kind,origin_id,destination,source_code,target_code,reference_no,remaining)
            SELECT ?,UUID(),'RECEIPT',?,'CC',?,location_code,?,? FROM warehouse_locations WHERE id=?
            """,doc,receiptId,no,no,qty,loc);
        db.update("UPDATE exception_actions SET receipt_link=? WHERE document_id=?",receiptId,doc);
        db.update("""
            INSERT INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status,abnormal_qty)
            VALUES(?,?,?,'LOCATED',?) ON DUPLICATE KEY UPDATE abnormal_qty=abnormal_qty+?
            """,wh,goods,loc,qty,qty);
        db.update("""
            INSERT INTO warehouse_goods_stock_flows(document_id,warehouse_id,warehouse_goods_id,location_id,flow_type,
            abnormal_delta,available_before,available_after,pending_before,pending_after,unit_cost_snapshot,cost_amount_snapshot,operator_id)
            VALUES(?,?,?,?,'EXCEPTION_IN',?,0,0,0,0,?,?,?)
            """,doc,wh,goods,loc,qty,price,value,user.id());
    }

    @PostMapping("/wrong-deliveries/{id}/return") @Transactional
    public ApiResponse<Map<String,Object>> returnWrong(@PathVariable long id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.exceptions.process");require(user,"warehouse.goods.outbound");require(user,"warehouse.location_stock.view");
        String tracking=Objects.toString(body.get("tracking"),"").trim();
        if(tracking.isEmpty()||tracking.length()>100)throw new IllegalArgumentException("请填写物流单号，最多 100 字");
        var rows=db.queryForList("SELECT tracking_no FROM wrong_deliveries WHERE id=? FOR UPDATE",String.class,id);
        if(rows.isEmpty())throw new IllegalArgumentException("错发记录不存在");
        if(rows.get(0)==null){
            if(db.update("""
                UPDATE warehouse_location_task_claims SET status='DONE',closed_at=NOW(),closed_by=?
                WHERE task_type='WRONG' AND source_type='WRONG_DELIVERY' AND source_id=? AND status='OPEN'
                """,user.id(),id)!=1)throw new IllegalArgumentException("库位占用记录异常");
            db.update("UPDATE wrong_deliveries SET tracking_no=?,returned_by=?,returned_at=NOW() WHERE id=?",tracking,user.id(),id);
        }else if(!tracking.equals(rows.get(0)))throw new IllegalArgumentException("该批已寄出，请刷新核实物流单号");
        return ApiResponse.ok(Map.of("id",id));
    }

    private Map<String,Object> receiveLine(long orderId,long itemId,Map<String,Object> common,Map<String,Object> line,AuthUser user) {
        long warehouse=line.containsKey("warehouseId")?id(line,"warehouseId"):id(common,"warehouseId");
        BigDecimal physical=qty(line,"quantity",true),price=qty(line,"actualUnitPrice",false);
        BigDecimal bad=line.containsKey("defects")?qty(line,"defects",false):ZERO;
        BigDecimal wrong=line.containsKey("wrong")?qty(line,"wrong",false):ZERO;
        BigDecimal amount=physical.subtract(wrong),good=amount.subtract(bad);
        if(good.signum()<0)throw new IllegalArgumentException("残次和错发合计不可超过实到件数");
        String reason=Objects.toString(line.get("qualityReason"),"").trim();
        if(bad.signum()>0||wrong.signum()>0){
            require(user,"warehouse.exceptions.process");
            exists("SELECT COUNT(*) FROM warehouses WHERE id=? AND status='ACTIVE'",warehouse,"收货仓库已停用");
            if(reason.isEmpty()||reason.length()>500)throw new IllegalArgumentException("请填写异常原因及错发实物描述，最多 500 字");
        }
        long location=good.signum()>0?id(line,"locationId"):0;
        Map<String,Object> item=item(orderId,itemId);long goods=((Number)item.get("goodsId")).longValue();Long purchaseWarehouse=db.queryForObject("SELECT warehouse_id FROM purchase_orders WHERE id=?",Long.class,orderId);if(purchaseWarehouse==null||purchaseWarehouse!=warehouse)throw new IllegalArgumentException("收货仓库必须与采购单仓库一致");
        if(dec(item.get("receivedQty")).add(amount).compareTo(dec(item.get("confirmedQty")))>0&&blank(line.get("overReceiptReason")))throw new IllegalArgumentException("超过确认量的收货必须填写原因");
        String note=String.valueOf(line.getOrDefault("note",""));if(note.length()>1000)throw new IllegalArgumentException("收货备注最多 1000 字");
        Long replacement=null;
        String tracking=Objects.toString(line.get("replacementTracking"),"").trim();
        if(line.get("wrongDeliveryId")!=null){
            require(user,"warehouse.exceptions.process");
            replacement=id(line,"wrongDeliveryId");
            if(tracking.isBlank()||tracking.length()>100||wrong.signum()>0)
                throw new IllegalArgumentException("请填写补发物流单号，再次错发请另外登记");
            var batches=db.queryForList("""
                SELECT quantity FROM wrong_deliveries WHERE id=? AND warehouse_id=? AND order_item_id=?
                  AND returned_at IS NOT NULL FOR UPDATE
                """,BigDecimal.class,replacement,warehouse,itemId);
            var prior=db.queryForList("""
                SELECT r.received_qty FROM wrong_delivery_replacements l JOIN purchase_receipts r ON r.id=l.receipt_id
                WHERE l.wrong_id=? FOR UPDATE
                """,BigDecimal.class,replacement);
            if(batches.isEmpty()||prior.stream().reduce(amount,BigDecimal::add).compareTo(batches.get(0))>0
                    ||dec(item.get("receivedQty")).add(amount).compareTo(dec(item.get("confirmedQty")))>0)
                throw new IllegalArgumentException("补发数量超过该批或采购明细待收量，或批次不属于该明细");
        }
        String no=nextCode("PURCHASE_RECEIPT","PR");
        if(wrong.signum()>0){
            if(Boolean.TRUE.equals(common.get("receiveAll")))throw new IllegalArgumentException("错发请使用勾选收货");
            long tg=qualityBin(warehouse,-1,"TG",id(line,"tgId"),wrong);
            db.update("""
                INSERT INTO wrong_deliveries(batch_no,order_item_id,warehouse_id,location_id,location_code,quantity,description,received_by)
                SELECT ?,?,?,id,location_code,?,?,? FROM warehouse_locations WHERE id=?
                """,no,itemId,warehouse,wrong,reason,user.id(),tg);
            db.update("""
                INSERT INTO warehouse_location_task_claims(warehouse_id,location_id,task_type,source_type,source_id,planned_qty)
                VALUES(?,?,'WRONG','WRONG_DELIVERY',?,?)
                """,warehouse,tg,lastId(),wrong);
            if(amount.signum()==0)return Map.of("itemId",itemId,"receiptNo",no,"quantity",ZERO,"wrong",wrong);
        }
        lockActive(goods);
        lockCost(warehouse,goods);
        Map<String,Object> cost=cost(warehouse,goods);BigDecimal beforeQty=dec(cost.get("quantity")),beforeTotal=dec(cost.get("total_cost"));
        var allocations=db.queryForList("SELECT allocated FROM purchase_charge_lines WHERE item_id=? FOR UPDATE",BigDecimal.class,itemId);
        BigDecimal fee=allocations.isEmpty()?ZERO:installment(allocations.get(0),dec(item.get("confirmedQty")),dec(item.get("receivedQty")),amount);
        BigDecimal rawPrice=price;
        BigDecimal incoming=amount.multiply(rawPrice).setScale(4,RoundingMode.HALF_UP).add(fee);
        if(fee.signum()>0)price=incoming.divide(amount,6,RoundingMode.HALF_UP);
        BigDecimal afterQty=beforeQty.add(amount),afterTotal=beforeTotal.add(incoming),beforeAverage=dec(cost.get("average_unit_cost"));
        BigDecimal coveredNegative=BigDecimal.ZERO,variance=BigDecimal.ZERO;
        if(beforeQty.signum()<0){coveredNegative=amount.min(beforeQty.negate());BigDecimal targetTotal=afterQty.signum()>0?afterQty.multiply(price).setScale(4,RoundingMode.HALF_UP):afterQty.multiply(beforeAverage).setScale(4,RoundingMode.HALF_UP);variance=afterTotal.subtract(targetTotal);afterTotal=targetTotal;}
        BigDecimal afterAverage=afterQty.signum()==0?beforeAverage:afterTotal.divide(afterQty,6,RoundingMode.HALF_UP);
        db.update("INSERT INTO purchase_receipts(receipt_no,purchase_order_id,purchase_order_item_id,warehouse_goods_id,warehouse_id,received_qty,actual_unit_price,over_receipt_reason,receipt_note,received_by) VALUES (?,?,?,?,?,?,?,?,?,?)",no,orderId,itemId,goods,warehouse,amount,rawPrice,line.get("overReceiptReason"),note,user.id());long receiptId=lastId();
        if(!allocations.isEmpty())db.update("INSERT INTO receipt_charges(receipt_id,applied) VALUES (?,?)",receiptId,fee);
        boolean pendingPutaway=good.signum()>0&&checkReceiptLocation(warehouse,location,goods,user,orderId,itemId,receiptId,good);
        if(replacement!=null)db.update("INSERT INTO wrong_delivery_replacements(receipt_id,wrong_id,tracking_no) VALUES(?,?,?)",receiptId,replacement,tracking);
        if(coveredNegative.signum()>0)db.update("INSERT INTO warehouse_goods_negative_cost_variances(purchase_receipt_id,warehouse_id,warehouse_goods_id,covered_negative_qty,variance_amount) VALUES (?,?,?,?,?)",receiptId,warehouse,goods,coveredNegative,variance);
        db.update("INSERT INTO warehouse_goods_cost_layers(warehouse_id,warehouse_goods_id,purchase_receipt_id,quantity,actual_unit_price,amount,average_before,average_after) VALUES (?,?,?,?,?,?,?,?)",warehouse,goods,receiptId,amount,price,incoming,beforeAverage,afterAverage);
        db.update("UPDATE warehouse_goods_costs SET quantity=?,total_cost=?,average_unit_cost=? WHERE warehouse_id=? AND warehouse_goods_id=?",afterQty,afterTotal,afterAverage,warehouse,goods);
        BigDecimal normalValue=fee.signum()>0?incoming.multiply(good).divide(amount,4,RoundingMode.HALF_UP):good.multiply(price).setScale(4,RoundingMode.HALF_UP);
        if(good.signum()>0){
            long doc=document("RECEIPT",warehouse,goods,receiptId,null,location,good,price,normalValue,user.id());
            change(doc,warehouse,goods,location,"RECEIPT",pendingPutaway?ZERO:good,pendingPutaway?good:ZERO,price,normalValue,user.id());
        }
        if(bad.signum()>0)defectReceipt(warehouse,goods,id(line,"ccId"),bad,price,incoming.subtract(normalValue),receiptId,no,reason,user);
        db.update("UPDATE purchase_order_items SET received_qty=received_qty+? WHERE id=?",amount,itemId);
        db.update("UPDATE fulfillment_shortages SET status='RECEIVED',resolved_at=CURRENT_TIMESTAMP WHERE purchase_order_item_id=? AND status='PURCHASE_LINKED' AND (SELECT received_qty FROM purchase_order_items WHERE id=?)-COALESCE((SELECT SUM(d.quantity) FROM warehouse_goods_stock_documents d JOIN purchase_receipts r ON r.id=d.purchase_receipt_id JOIN exception_actions e ON e.document_id=d.id WHERE r.purchase_order_item_id=?),0)>=COALESCE(required_goods_qty,shortage_qty)",itemId,itemId,itemId);
        return Map.of("itemId",itemId,"receiptNo",no,"quantity",amount,"locationId",location,"pendingPutaway",pendingPutaway,"defects",bad,"wrong",wrong);
    }

    private BigDecimal unplanned(long warehouse,long goods,long from){
        var pending=db.queryForList("""
            SELECT pending_putaway_qty FROM warehouse_goods_location_balances
            WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? FOR UPDATE
            """,BigDecimal.class,warehouse,goods,from);
        if(pending.isEmpty())return ZERO;
        var reserved=db.queryForList("""
            SELECT c.planned_qty FROM putaway_plans p JOIN warehouse_location_task_claims c
              ON c.source_id=p.id AND c.task_type='SPLIT' AND c.status='OPEN'
            WHERE p.warehouse_id=? AND p.goods_id=? AND p.from_id=? FOR UPDATE
            """,BigDecimal.class,warehouse,goods,from);
        return pending.get(0).subtract(reserved.stream().reduce(ZERO,BigDecimal::add));
    }

    @GetMapping("/split")
    public ApiResponse<Map<String,Object>> splitList(@RequestParam long warehouseId,@RequestParam long goodsId,
            @RequestParam long sourceLocationId,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.putaway");
        return ApiResponse.ok(Map.of("items",db.queryForList("""
            SELECT c.id,c.planned_qty quantity,l.location_code code,l.location_name address,k.box_code futureCode,k.override_reason reason
            FROM putaway_plans p JOIN warehouse_location_task_claims c ON c.source_id=p.id
            JOIN warehouse_location_policy l ON l.id=c.location_id
            LEFT JOIN bh_cards k ON k.claim_id=c.id
            WHERE p.warehouse_id=? AND p.goods_id=? AND p.from_id=? AND c.task_type='SPLIT'
            AND c.status='OPEN' ORDER BY c.id
            """,warehouseId,goodsId,sourceLocationId)));
    }

    @PostMapping("/split") @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String,Object>> split(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.putaway");
        long wh=id(body,"warehouseId"),goods=id(body,"goodsId"),from=id(body,"sourceLocationId");
        lockGood(goods);
        checkLocation(wh,from,true);
        var existing=db.queryForList("SELECT id,warehouse_id,goods_id,from_id FROM putaway_plans WHERE request_key=?",key(body));
        if(!existing.isEmpty()){
            var p=existing.get(0);
            if(id(p,"warehouse_id")!=wh||id(p,"goods_id")!=goods||id(p,"from_id")!=from)
                throw new IllegalArgumentException("重复请求与原任务不符");
            return splitList(wh,goods,from,user);
        }
        var pending=unplanned(wh,goods,from);
        if(pending.signum()<=0)throw new IllegalArgumentException("没有可分配的待上架数量，请刷新");
        var suggestion=WarehouseLocationsController.suggest(db,wh,goods,pending);
        var lines=(List<Map<String,Object>>)suggestion.get("lines");
        String reason=null;
        if(body.containsKey("overflowAddress")){
            reason=Objects.toString(body.get("reason"),"").trim();
            if(reason.isBlank()||reason.length()>300)throw new IllegalArgumentException("请填写 1 至 300 字的改位原因");
            if(!lines.isEmpty())throw new IllegalArgumentException("请先自动分配本段可用容量");
            var targets=db.queryForList("""
                SELECT z.location_id,l.capacity_qty FROM bh_slots z
                JOIN warehouse_locations l ON l.id=z.location_id
                JOIN warehouse_goods g ON g.id=? LEFT JOIN goods_code_issues i ON i.goods_id=g.id
                WHERE z.warehouse_id=? AND z.address=? AND l.status='ACTIVE' AND l.capacity_qty IS NOT NULL
                AND COALESCE(i.display_code,g.goods_code) REGEXP CONCAT('^',z.category,'-[0-9]{4,9}$')
                AND CAST(SUBSTRING_INDEX(COALESCE(i.display_code,g.goods_code),'-',-1) AS UNSIGNED) NOT BETWEEN z.first_no AND z.last_no
                AND NOT EXISTS(SELECT 1 FROM bh_cards b WHERE b.live_location=z.location_id)
                FOR UPDATE
                """,goods,wh,Objects.toString(body.get("overflowAddress"),"").trim());
            if(targets.isEmpty())throw new IllegalArgumentException("请指定本仓同品类其他号段、有容量的空格固定地址");
            var target=targets.get(0);
            lines=List.of(Map.of("locationId",target.get("location_id"),"quantity",pending.min(dec(target.get("capacity_qty")))));
        }
        if(lines.isEmpty())throw new IllegalArgumentException("没有可用容量，请补充本段容量或指定同品类溢出箱");
        db.update("INSERT INTO putaway_plans(request_key,warehouse_id,goods_id,from_id,created_by) VALUES(?,?,?,?,?)",key(body),wh,goods,from,user.id());
        long plan=lastId();
        for(var line:lines){
            long to=id(line,"locationId");
            var quantity=dec(line.get("quantity"));
            validateSplitTarget(wh,goods,to);
            BinCapacity.requireRoom(db,wh,to,quantity);
            db.update("""
                INSERT INTO warehouse_location_task_claims(warehouse_id,location_id,task_type,source_type,source_id,planned_qty)
                VALUES(?,?,'SPLIT','PUTAWAY_PLAN',?,?)
                """,wh,to,plan,quantity);
            ReserveBoxes.reserve(db,wh,goods,to,lastId(),reason);
        }
        return splitList(wh,goods,from,user);
    }

    private void validateSplitTarget(long wh,long goods,long to){
        var rows=db.queryForList("""
            SELECT l.location_type FROM warehouse_location_policy l JOIN warehouses w ON w.id=l.warehouse_id
            JOIN warehouse_location_nodes v ON v.id=l.level_id JOIN warehouse_location_nodes s ON s.id=v.parent_id
            JOIN warehouse_location_nodes a ON a.id=s.parent_id JOIN warehouse_goods g ON g.id=?
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            WHERE l.id=? AND l.warehouse_id=? AND w.status='ACTIVE' AND l.status='ACTIVE'
            AND l.capacity_qty IS NOT NULL AND ((a.node_code='RC' AND l.location_type='PRIMARY_PICK'
            AND l.location_code=COALESCE(i.display_code,g.goods_code)
            AND NOT EXISTS (SELECT 1 FROM warehouse_goods_location_assignments x WHERE x.warehouse_id=w.id
              AND x.warehouse_goods_id=g.id AND x.is_primary_pick=TRUE AND x.status='ACTIVE' AND x.location_id<>l.id))
            OR (a.node_code='BH' AND l.location_type='STORAGE')) FOR UPDATE
            """,String.class,goods,to,wh);
        if(rows.isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE'
            AND warehouse_goods_id<>? FOR UPDATE
            """,to,goods).isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_goods_location_balances WHERE location_id=? AND (abnormal_qty<>0 OR available_qty<0
            OR (warehouse_goods_id<>? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0))) FOR UPDATE
            """,to,goods).isEmpty()||!db.queryForList("""
            SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE
            """,to).isEmpty())throw new IllegalArgumentException("目标库位状态已变化，请重新分箱");

    }

    @PostMapping("/split/{lineId}/{action}") @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> closeSplit(@PathVariable long lineId,@PathVariable String action,
            @RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.goods.putaway");
        if(!Set.of("confirm","cancel").contains(action))throw new IllegalArgumentException("未知操作");
        boolean confirm="confirm".equals(action);
        var tasks=db.queryForList("""
            SELECT c.status,c.location_id,c.planned_qty,c.warehouse_id,p.goods_id,p.from_id,l.scan_code,l.location_code
            FROM warehouse_location_task_claims c JOIN putaway_plans p ON p.id=c.source_id
            JOIN warehouse_location_policy l ON l.id=c.location_id
            WHERE c.id=? AND c.task_type='SPLIT' FOR UPDATE
            """,lineId);
        if(tasks.isEmpty())throw new IllegalArgumentException("分箱任务不存在");
        var line=tasks.get(0);
        String status=confirm?"DONE":"CANCELLED";
        if(status.equals(line.get("status")))return ApiResponse.ok(Map.of("status",status));
        if(!"OPEN".equals(line.get("status")))throw new IllegalArgumentException("该分箱任务已关闭");
        if(confirm && !Boolean.TRUE.equals(body.get("manual"))){
            var expected=line.get("scan_code")==null?line.get("location_code"):line.get("scan_code");
            if(!expected.equals(Objects.toString(body.get("scan"),"").trim()))throw new IllegalArgumentException("请扫描目标库位的扫码编码");
        }
        db.update("UPDATE warehouse_location_task_claims SET status=?,closed_by=?,closed_at=NOW() WHERE id=?",status,user.id(),lineId);
        ReserveBoxes.finish(db,lineId,confirm);
        if(confirm){
            long wh=id(line,"warehouse_id"),goods=id(line,"goods_id"),to=id(line,"location_id"),from=id(line,"from_id");
            lockGood(goods);
            validateSplitTarget(wh,goods,to);
            var result=postPutaway(wh,goods,from,to,dec(line.get("planned_qty")),user,true);
            db.update("UPDATE warehouse_location_task_claims SET stock_document_id=? WHERE id=?",result.get("documentId"),lineId);
        }
        return ApiResponse.ok(Map.of("status",status));
    }

    @PostMapping("/putaway") @Transactional
    public ApiResponse<Map<String,Object>> putaway(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.putaway");Map<String,Object> prior=begin("PUTAWAY",body,user);if(prior!=null)return ApiResponse.ok(prior);
        long warehouse=id(body,"warehouseId"),goods=id(body,"goodsId"),from=id(body,"sourceLocationId"),to=id(body,"targetLocationId");BigDecimal amount=qty(body,"quantity",true);
        var result=postPutaway(warehouse,goods,from,to,amount,user,false);
        finish("PUTAWAY",body,id(result,"documentId"),result);
        return ApiResponse.ok(result);
    }

    private Map<String,Object> postPutaway(long warehouse,long goods,long from,long to,BigDecimal amount,AuthUser user,boolean split){
        if(from==to)throw new IllegalArgumentException("来源和目标库位不能相同");
        checkLocation(warehouse,from,true);
        lockGood(goods);
        if(unplanned(warehouse,goods,from).compareTo(amount)<0)throw new IllegalArgumentException("未预留的待上架数量不足，请核对分箱任务");
        boolean bindingCreated=checkPutawayTarget(warehouse,to,goods,user,split);
        lockCost(warehouse,goods);Map<String,Object> c=cost(warehouse,goods);BigDecimal unit=dec(c.get("average_unit_cost")),value=amount.multiply(unit).setScale(4,RoundingMode.HALF_UP);
        long doc=document("PUTAWAY",warehouse,goods,null,from,to,amount,unit,value,user.id());
        if(bindingCreated)receivingAudit(user,"warehouse.putaway.location.bind","warehouse_goods_location_assignment",Objects.requireNonNull(db.queryForObject("SELECT id FROM warehouse_goods_location_assignments WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? AND status='ACTIVE'",Long.class,warehouse,goods,to)),Map.of("documentId",doc,"warehouseId",warehouse,"goodsId",goods,"locationId",to));
        change(doc,warehouse,goods,from,"PUTAWAY_OUT",ZERO,amount.negate(),unit,value.negate(),user.id());
        change(doc,warehouse,goods,to,"PUTAWAY_IN",amount,ZERO,unit,value,user.id());
        return Map.of("documentId",doc,"bindingCreated",bindingCreated,"targetLocationId",to);
    }

    @GetMapping("/replenishment")
    public ApiResponse<Map<String,Object>> replenishment(@RequestParam long warehouseId,
            @RequestParam(required=false) Long goodsId,@AuthenticationPrincipal AuthUser user){
        require(user,"warehouse.location_stock.view");
        var rows=db.queryForList("""
            SELECT g.id goodsId,COALESCE(i.display_code,g.goods_code) goodsCode,g.goods_name goodsName,
              l.id sourceLocationId,l.location_code sourceCode,b.available_qty-COALESCE(op.held,0) freeQty,
              COALESCE(op.held,0) heldQty,r.id targetLocationId,r.location_code targetCode,
              COALESCE(rb.available_qty,0) dailyQty,r.capacity_qty-COALESCE(u.usedQty,0) room
            FROM warehouse_goods_location_balances b
            JOIN warehouse_goods g ON g.id=b.warehouse_goods_id AND g.is_deleted=FALSE
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            JOIN warehouse_location_policy l ON l.id=b.location_id AND l.zone_code='BH' AND l.bin_use='GOODS' AND l.status='ACTIVE'
            LEFT JOIN open_goods_picks op ON op.warehouse_id=b.warehouse_id AND op.warehouse_goods_id=g.id AND op.location_id=l.id
            LEFT JOIN warehouse_location_policy r ON r.warehouse_id=b.warehouse_id AND r.location_code=COALESCE(i.display_code,g.goods_code)
              AND r.zone_code='RC' AND r.bin_use='GOODS' AND r.status='ACTIVE'
            LEFT JOIN warehouse_goods_location_balances rb ON rb.location_id=r.id AND rb.warehouse_goods_id=g.id
            LEFT JOIN (SELECT location_id,SUM(available_qty+locked_qty+pending_putaway_qty+abnormal_qty) usedQty
                       FROM warehouse_goods_location_balances GROUP BY location_id) u ON u.location_id=r.id
            WHERE b.warehouse_id=? AND b.available_qty>0 AND NOT EXISTS(SELECT 1 FROM goods_retirements r WHERE r.live_goods=g.id) AND (? IS NULL OR g.id=?)
            ORDER BY dailyQty,goodsCode,sourceCode LIMIT 500
            """,warehouseId,goodsId,goodsId);
        return ApiResponse.ok(Map.of("items",rows));
    }

    @PostMapping("/moves") @Transactional
    public ApiResponse<Map<String,Object>> move(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.move");Map<String,Object> prior=begin("MOVE",body,user);if(prior!=null)return ApiResponse.ok(prior);
        long warehouse=id(body,"warehouseId"),goods=id(body,"goodsId"),from=id(body,"sourceLocationId"),to=id(body,"targetLocationId");BigDecimal amount=qty(body,"quantity",true);
        if(from==to)throw new IllegalArgumentException("来源和目标库位不能相同");checkLocation(warehouse,from,false);checkLocation(warehouse,to,false);
        lockGood(goods);
        if("BH_RC".equals(body.get("purpose"))){
            if(LocationRules.primary(db,warehouse,goods,from)||!LocationRules.primary(db,warehouse,goods,to))
                throw new IllegalArgumentException("补货只能从备货箱转到同名日常位");
            for(String side:List.of("source","target")){
                long location="source".equals(side)?from:to;
                var bin=db.queryForMap("SELECT location_code,scan_code FROM warehouse_locations WHERE id=? FOR UPDATE",location);
                String scan=Objects.toString(body.get(side+"Scan"),"").trim();
                if(!bin.get("location_code").equals(body.get(side+"Code")) ||
                    (!scan.isEmpty()&&!scan.equals(bin.get("location_code"))&&!scan.equals(bin.get("scan_code"))))
                    throw new IllegalArgumentException("库位已变更或扫码不匹配，请核对后刷新");
            }
        }
        checkPutawayTarget(warehouse,to,goods,user,true);
        lockCost(warehouse,goods);Map<String,Object> c=cost(warehouse,goods);BigDecimal unit=dec(c.get("average_unit_cost")),value=amount.multiply(unit).setScale(4,RoundingMode.HALF_UP);
        long doc=document("MOVE",warehouse,goods,null,from,to,amount,unit,value,user.id());
        change(doc,warehouse,goods,from,"MOVE_OUT",amount.negate(),ZERO,unit,value.negate(),user.id());
        change(doc,warehouse,goods,to,"MOVE_IN",amount,ZERO,unit,value,user.id());
        Map<String,Object> result=Map.of("documentId",doc);finish("MOVE",body,doc,result);return ApiResponse.ok(result);
    }

    @PostMapping("/outbound") @Transactional
    public ApiResponse<Map<String,Object>> outbound(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user) {
        require(user,"warehouse.goods.outbound");Map<String,Object> prior=begin("OUTBOUND",body,user);if(prior!=null)return ApiResponse.ok(prior);
        long warehouse=id(body,"warehouseId"),goods=id(body,"goodsId"),from=id(body,"sourceLocationId");BigDecimal amount=qty(body,"quantity",true);
        String reason=String.valueOf(body.getOrDefault("reason","")).trim();if(reason.isEmpty()||reason.length()>500)throw new IllegalArgumentException("出库原因必填，最多 500 字符");
        ExceptionController.requireTrading(db,goods);
        GoodsStockService.Outbound written=new GoodsStockService(db).outbound(warehouse,goods,from,amount,user.id(),reason,null,null,false);
        Map<String,Object> result=Map.of("documentId",written.documentId(),"unitCostSnapshot",written.unitCost(),"costAmountSnapshot",written.amount());finish("OUTBOUND",body,written.documentId(),result);return ApiResponse.ok(result);
    }

    @GetMapping("/stock")
    public ApiResponse<Map<String,Object>> stock(@RequestParam(required=false) Long warehouseId,@RequestParam(required=false) Long goodsId,@AuthenticationPrincipal AuthUser user) {
        view(user);String where=" WHERE 1=1";List<Object> args=new ArrayList<>();if(warehouseId!=null){where+=" AND b.warehouse_id=?";args.add(warehouseId);}if(goodsId!=null){where+=" AND b.warehouse_goods_id=?";args.add(goodsId);}
        return ApiResponse.ok(Map.of("items",db.queryForList("SELECT b.warehouse_id warehouseId,w.warehouse_code warehouseCode,b.warehouse_goods_id goodsId,g.goods_code goodsCode,g.goods_name goodsName,g.specification,b.location_id locationId,l.location_code locationCode,l.location_type locationType,b.available_qty physicalQty,CASE WHEN l.status='ACTIVE' AND l.bin_use='GOODS' THEN b.available_qty ELSE 0 END availableQty,b.pending_putaway_qty pendingPutawayQty,c.average_unit_cost averageUnitCost,c.total_cost warehouseTotalCost FROM warehouse_goods_location_balances b JOIN warehouses w ON w.id=b.warehouse_id JOIN warehouse_goods g ON g.id=b.warehouse_goods_id LEFT JOIN warehouse_location_policy l ON l.id=b.location_id LEFT JOIN warehouse_goods_costs c ON c.warehouse_id=b.warehouse_id AND c.warehouse_goods_id=b.warehouse_goods_id"+where+" ORDER BY b.id DESC LIMIT 500",args.toArray())));
    }

    @GetMapping("/flows")
    public ApiResponse<Map<String,Object>> flows(@RequestParam(required=false) Long warehouseId,@RequestParam(required=false) Long goodsId,@AuthenticationPrincipal AuthUser user) {
        view(user);String where=" WHERE 1=1";List<Object> args=new ArrayList<>();if(warehouseId!=null){where+=" AND f.warehouse_id=?";args.add(warehouseId);}if(goodsId!=null){where+=" AND f.warehouse_goods_id=?";args.add(goodsId);}
        return ApiResponse.ok(Map.of("items",db.queryForList("SELECT f.id,f.document_id documentId,d.document_type documentType,f.flow_type flowType,f.warehouse_id warehouseId,f.warehouse_goods_id goodsId,g.goods_code goodsCode,f.location_id locationId,COALESCE(bc.box_code,l.location_code) locationCode,bc.id cardId,bc.display_code displayCode,l.location_name address,f.abnormal_delta abnormalDelta,f.available_delta availableDelta,f.pending_putaway_delta pendingPutawayDelta,f.available_before availableBefore,f.available_after availableAfter,f.pending_before pendingBefore,f.pending_after pendingAfter,f.unit_cost_snapshot unitCostSnapshot,f.cost_amount_snapshot costAmountSnapshot,f.operator_id operatorId,f.created_at createdAt FROM warehouse_goods_stock_flows f JOIN warehouse_goods_stock_documents d ON d.id=f.document_id JOIN warehouse_goods g ON g.id=f.warehouse_goods_id JOIN warehouse_location_policy l ON l.id=f.location_id LEFT JOIN bh_cards bc ON bc.location_id=f.location_id AND bc.goods_id=f.warehouse_goods_id AND f.created_at>=bc.active_at AND (bc.closed_at IS NULL OR f.created_at<bc.closed_at)"+where+" ORDER BY f.id DESC LIMIT 500",args.toArray())));
    }

    private void change(long doc,long warehouse,long goods,long location,String type,BigDecimal availableDelta,BigDecimal pendingDelta,BigDecimal unit,BigDecimal value,long operator) {
        BinCapacity.requireRoom(db,warehouse,location,availableDelta.add(pendingDelta));
        db.update("INSERT IGNORE INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status) VALUES (?,?,?,'LOCATED')",warehouse,goods,location);
        Map<String,Object> before=db.queryForMap("SELECT available_qty,pending_putaway_qty FROM warehouse_goods_location_balances WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? FOR UPDATE",warehouse,goods,location);
        BigDecimal available=dec(before.get("available_qty")),pending=dec(before.get("pending_putaway_qty"));BigDecimal nextAvailable=available.add(availableDelta),nextPending=pending.add(pendingDelta);
        if(availableDelta.signum()<0)PickStock.require(db,warehouse,goods,location,availableDelta.negate());
        if(nextAvailable.signum()<0||nextPending.signum()<0)throw new IllegalArgumentException("来源库位数量不足；货品库位库存不允许负数");
        db.update("UPDATE warehouse_goods_location_balances SET available_qty=?,pending_putaway_qty=? WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=?",nextAvailable,nextPending,warehouse,goods,location);
        db.update("INSERT INTO warehouse_goods_stock_flows(document_id,warehouse_id,warehouse_goods_id,location_id,flow_type,available_delta,pending_putaway_delta,available_before,available_after,pending_before,pending_after,unit_cost_snapshot,cost_amount_snapshot,operator_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",doc,warehouse,goods,location,type,availableDelta,pendingDelta,available,nextAvailable,pending,nextPending,unit,value,operator);
    }

    private void lockGood(long goods){
        ExceptionController.requireTrading(db,goods);
        lockActive(goods);
    }
    private void lockActive(long goods){
        List<Long> rows=db.query("SELECT id FROM warehouse_goods WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE FOR UPDATE",(rs,n)->rs.getLong(1),goods);
        if(rows.isEmpty())throw new IllegalArgumentException("货品不存在或已停用");
    }

    /** A newly selected empty putaway bin becomes a normal, non-primary binding in this transaction. */
    private void syncPrimary(long warehouse,long goods,long location,boolean primary){
        db.update("UPDATE warehouse_goods_location_assignments SET is_primary_pick=? WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? AND status='ACTIVE' AND is_primary_pick<>?",primary,warehouse,goods,location,primary);
    }

    private boolean checkPutawayTarget(long warehouse,long location,long goods,AuthUser user,boolean split){
        List<String> types=db.query("SELECT l.location_type FROM warehouse_location_policy l JOIN warehouses w ON w.id=l.warehouse_id WHERE l.warehouse_id=? AND l.id=? AND l.status='ACTIVE' AND w.status='ACTIVE' AND l.bin_use='GOODS' FOR UPDATE",(rs,n)->rs.getString(1),warehouse,location);
        if(types.isEmpty())throw new IllegalArgumentException("目标库位不存在、已停用或不属于当前启用仓库");
        boolean primary=LocationRules.primary(db,warehouse,goods,location);
        if(!Set.of("STORAGE","PRIMARY_PICK").contains(types.get(0)))throw new IllegalArgumentException("上架目标必须是日常或备货区库位");

        List<Long> assigned=db.query("SELECT warehouse_goods_id FROM warehouse_goods_location_assignments WHERE warehouse_id=? AND location_id=? AND status='ACTIVE' FOR UPDATE",(rs,n)->rs.getLong(1),warehouse,location);
        if(assigned.size()>1)throw new IllegalArgumentException("目标库位存在多个有效货品绑定，请先整理货品位点绑定");
        if(!assigned.isEmpty()){
            if(assigned.get(0)!=goods)throw new IllegalArgumentException("目标库位已绑定其他货品，请选择本货品已绑定位或空闲位");
            syncPrimary(warehouse,goods,location,primary);
            return false;
        }

        Long occupied=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE warehouse_id=? AND location_id=? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0)",Long.class,warehouse,location);
        if(!split&&occupied!=null&&occupied>0)throw new IllegalArgumentException("空闲目标库位已有库存，请选择其他库位");
        Long tasks=db.queryForObject("SELECT COUNT(*) FROM warehouse_location_task_claims WHERE warehouse_id=? AND location_id=? AND status='OPEN'",Long.class,warehouse,location);
        if(tasks!=null&&tasks>0)throw new IllegalArgumentException("目标库位有未完成占用任务，请选择其他库位");

        int reactivated=db.update("UPDATE warehouse_goods_location_assignments SET status='ACTIVE',is_primary_pick=? WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? AND status='INACTIVE'",primary,warehouse,goods,location);
        if(reactivated==0)db.update("INSERT INTO warehouse_goods_location_assignments(warehouse_id,warehouse_goods_id,location_id,is_primary_pick,created_by) VALUES (?,?,?,?,?)",warehouse,goods,location,primary,user.id());
        return true;
    }

    private long document(String type,long warehouse,long goods,Long receipt,Long from,Long to,BigDecimal amount,BigDecimal unit,BigDecimal value,long operator){db.update("INSERT INTO warehouse_goods_stock_documents(document_type,warehouse_id,warehouse_goods_id,purchase_receipt_id,source_location_id,target_location_id,quantity,unit_cost_snapshot,cost_amount_snapshot,operator_id) VALUES (?,?,?,?,?,?,?,?,?,?)",type,warehouse,goods,receipt,from,to,amount,unit,value,operator);return lastId();}
    private void lockCost(long warehouse,long goods){db.update("INSERT IGNORE INTO warehouse_goods_costs(warehouse_id,warehouse_goods_id) VALUES (?,?)",warehouse,goods);Map<String,Object> c=cost(warehouse,goods);if(!"ACTUAL".equals(c.get("cost_status")))throw new IllegalArgumentException("该货品历史成本未确认，请先核定期初成本");BigDecimal located=db.queryForObject("SELECT COALESCE(SUM(available_qty+locked_qty+pending_putaway_qty+abnormal_qty),0) FROM warehouse_goods_location_balances WHERE warehouse_id=? AND warehouse_goods_id=?",BigDecimal.class,warehouse,goods);if(dec(located).compareTo(dec(c.get("quantity")))!=0)throw new IllegalArgumentException("货品库位数量与成本账不一致；请先核定历史库存成本");}
    private Map<String,Object> cost(long warehouse,long goods){return db.queryForMap("SELECT quantity,total_cost,average_unit_cost,cost_status FROM warehouse_goods_costs WHERE warehouse_id=? AND warehouse_goods_id=? FOR UPDATE",warehouse,goods);}
    private void checkLocation(long warehouse,long location,boolean pending){
        var found=db.queryForList("""
            SELECT id FROM warehouse_location_policy WHERE warehouse_id=? AND id=?
              AND status='ACTIVE' AND bin_use=? FOR UPDATE
            """,Long.class,warehouse,location,pending?"PENDING":"GOODS");
        if(found.isEmpty())throw new IllegalArgumentException(pending?"请选择启用的待上架区库位":"请选择启用的日常或备货区库位");
    }
    private boolean checkReceiptLocation(long warehouse,long location,long goods,AuthUser user,long order,long itemId,long receiptId,BigDecimal qty){
        String type=db.query("SELECT l.location_type FROM warehouse_location_policy l JOIN warehouses w ON w.id=l.warehouse_id WHERE l.warehouse_id=? AND l.id=? AND l.status='ACTIVE' AND w.status='ACTIVE' AND l.bin_use IN ('PENDING','GOODS') FOR UPDATE",r->r.next()?r.getString(1):null,warehouse,location);
        if(type==null)throw new IllegalArgumentException("收货库位不存在、已停用或不属于采购仓库");
        BinCapacity.requireRoom(db,warehouse,location,qty);
        if("PENDING_PUTAWAY".equals(type))return true;
        ExceptionController.requireTrading(db,goods);
        if("STORAGE".equals(type)&&!db.queryForList("""
            SELECT z.location_id FROM bh_slots z LEFT JOIN bh_cards k ON k.live_location=z.location_id
            WHERE z.location_id=? AND z.warehouse_id=? AND k.id IS NULL FOR UPDATE
            """,location,warehouse).isEmpty()){
            if(BinCapacity.used(db,location,true).signum()>0 ||
               !db.queryForList("SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE",location).isEmpty())
                throw new IllegalArgumentException("备货箱已占用，请刷新后重选");
            db.update("""
                INSERT INTO warehouse_location_task_claims(warehouse_id,location_id,task_type,source_type,source_id,planned_qty,status)
                VALUES(?,?,'BH_RECEIPT','purchase_receipt',?,?,'DONE')
                """,warehouse,location,receiptId,qty);
            long claim=lastId();
            ReserveBoxes.reserve(db,warehouse,goods,location,claim,null);
            ReserveBoxes.finish(db,claim,true);
        }
        boolean primary=LocationRules.primary(db,warehouse,goods,location);
        if(!Set.of("STORAGE","PRIMARY_PICK").contains(type))throw new IllegalArgumentException("收货库位类型不允许收货");
        List<Long> assigned=db.query("SELECT warehouse_goods_id FROM warehouse_goods_location_assignments WHERE warehouse_id=? AND location_id=? AND status='ACTIVE' FOR UPDATE",(r,n)->r.getLong(1),warehouse,location);
        if(assigned.size()>1||(!assigned.isEmpty()&&assigned.get(0)!=goods))throw new IllegalArgumentException("收货库位已绑定其他货品");
        Long occupied=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE warehouse_id=? AND location_id=? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0)"+(assigned.isEmpty()?"":" AND warehouse_goods_id<>?"),Long.class,assigned.isEmpty()?new Object[]{warehouse,location}:new Object[]{warehouse,location,goods});
        if(occupied!=null&&occupied>0)throw new IllegalArgumentException("所选空库位已有库存，或已有其他货品库存");
        if(!assigned.isEmpty())syncPrimary(warehouse,goods,location,primary);
        if(assigned.isEmpty()){
            Long tasks=db.queryForObject("SELECT COUNT(*) FROM warehouse_location_task_claims WHERE warehouse_id=? AND location_id=? AND status='OPEN'",Long.class,warehouse,location);
            if(tasks!=null&&tasks>0)throw new IllegalArgumentException("所选空库位有未完成占用任务");
            int updated=db.update("UPDATE warehouse_goods_location_assignments SET status='ACTIVE',is_primary_pick=? WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=? AND status='INACTIVE'",primary,warehouse,goods,location);
            if(updated==0)db.update("INSERT INTO warehouse_goods_location_assignments(warehouse_id,warehouse_goods_id,location_id,is_primary_pick,created_by) VALUES (?,?,?,?,?)",warehouse,goods,location,primary,user.id());
            Long binding=db.queryForObject("SELECT id FROM warehouse_goods_location_assignments WHERE warehouse_id=? AND warehouse_goods_id=? AND location_id=?",Long.class,warehouse,goods,location);
            receivingAudit(user,"purchase.receipt.location.bind","warehouse_goods_location_assignment",Objects.requireNonNull(binding),Map.of("purchaseOrderId",order,"purchaseOrderItemId",itemId,"warehouseId",warehouse,"goodsId",goods,"locationId",location));
        }
        return false;
    }
    private void receivingAudit(AuthUser user,String action,String resource,long id,Map<String,Object> detail){try{db.update("INSERT INTO operation_logs(user_id,username,action,resource_type,resource_id,detail,success) VALUES (?,?,?,?,?,CAST(? AS JSON),TRUE)",user.id(),user.username(),action,resource,String.valueOf(id),json.writeValueAsString(detail));}catch(Exception e){throw new IllegalStateException("收货操作记录写入失败",e);}}
    private Map<String,Object> item(long order,long item){List<Map<String,Object>> rows=db.queryForList("SELECT warehouse_goods_id goodsId,ordered_qty orderedQty,confirmed_qty confirmedQty,received_qty receivedQty FROM purchase_order_items WHERE purchase_order_id=? AND id=? AND warehouse_goods_id IS NOT NULL FOR UPDATE",order,item);if(rows.isEmpty())throw new IllegalArgumentException("采购明细不存在");return rows.get(0);}
    private String orderStatus(long id){List<String> rows=db.query("SELECT status FROM purchase_orders WHERE id=? FOR UPDATE",(r,n)->r.getString(1),id);if(rows.isEmpty())throw new IllegalArgumentException("采购单不存在");return rows.get(0);}
    private void view(AuthUser user){if(!auth.hasPermission(user.id(),"menu.purchases")&&!auth.hasPermission(user.id(),"warehouse.location_stock.view"))throw new org.springframework.security.access.AccessDeniedException("没有查看货品采购和库存的权限");}
    private void require(AuthUser user,String permission){if(!auth.hasPermission(user.id(),permission))throw new org.springframework.security.access.AccessDeniedException("没有执行此操作的权限");}
    private void exists(String sql,long id,String error){if(db.queryForObject(sql,Integer.class,id)==0)throw new IllegalArgumentException(error);}
    private long lastId(){return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));}
    private String nextCode(String key,String prefix){LocalDate d=LocalDate.now(ZoneId.of("Asia/Shanghai"));db.update("INSERT INTO master_code_sequences(sequence_key,sequence_date,sequence_value) VALUES (?,?,1) ON DUPLICATE KEY UPDATE sequence_value=IF(sequence_date=VALUES(sequence_date),sequence_value+1,1),sequence_date=VALUES(sequence_date)",key,d);long n=Objects.requireNonNull(db.queryForObject("SELECT sequence_value FROM master_code_sequences WHERE sequence_key=? FOR UPDATE",Long.class,key));return prefix+d.format(DateTimeFormatter.BASIC_ISO_DATE)+String.format("%06d",n);}
    private static long id(Map<String,Object> body,String name){try{long v=Long.parseLong(String.valueOf(body.get(name)));if(v<=0)throw new Exception();return v;}catch(Exception e){throw new IllegalArgumentException(name+" 必须选择有效记录");}}
    private static BigDecimal qty(Map<String,Object> body,String name,boolean positive){try{BigDecimal v=new BigDecimal(String.valueOf(body.get(name)));if(v.scale()>4||v.precision()-v.scale()>14||(positive?v.signum()<=0:v.signum()<0))throw new Exception();return v.setScale(4);}catch(Exception e){throw new IllegalArgumentException(name+" 必须为最多四位小数的"+(positive?"正数":"非负数"));}}
    private static BigDecimal dec(Object value){return value==null?ZERO:new BigDecimal(value.toString());}
    private static boolean blank(Object value){return value==null||value.toString().isBlank();}
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> lines(Map<String,Object> body,String key){if(!(body.get(key) instanceof List<?> list))throw new IllegalArgumentException(key+" 必须是明细数组");return list.stream().map(v->{if(!(v instanceof Map<?,?> m))throw new IllegalArgumentException("明细格式错误");return (Map<String,Object>)m;}).toList();}
    private String hash(Map<String,Object> body){try{Map<String,Object> copy=new TreeMap<>(body);copy.remove("idempotencyKey");byte[] data=MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(copy));return HexFormat.of().formatHex(data);}catch(Exception e){throw new IllegalStateException("无法计算请求摘要",e);}}
    private String key(Map<String,Object> body){String key=String.valueOf(body.getOrDefault("idempotencyKey","")).trim();if(key.isEmpty()||key.length()>100)throw new IllegalArgumentException("幂等键必填且不得超过 100 字符");return key;}
    private Map<String,Object> begin(String type,Map<String,Object> body,AuthUser user){String key=key(body),hash=hash(body);db.update("INSERT INTO goods_purchase_commands(command_key,command_type,request_hash,result_id,result_json,created_by) VALUES (?,?,?,0,'{}',?) ON DUPLICATE KEY UPDATE id=id",key,type,hash,user.id());Map<String,Object> row=db.queryForMap("SELECT request_hash,result_id,result_json FROM goods_purchase_commands WHERE command_key=? AND command_type=? FOR UPDATE",key,type);if(!hash.equals(row.get("request_hash")))throw new IllegalArgumentException("该幂等键已用于不同请求");if(((Number)row.get("result_id")).longValue()==0)return null;try{return json.readValue(row.get("result_json").toString(),Map.class);}catch(Exception e){throw new IllegalStateException("已提交结果读取失败",e);}}
    private void finish(String type,Map<String,Object> body,long resultId,Map<String,Object> result){try{db.update("UPDATE goods_purchase_commands SET result_id=?,result_json=CAST(? AS JSON) WHERE command_type=? AND command_key=?",resultId,json.writeValueAsString(result),type,key(body));}catch(Exception e){throw new IllegalStateException("幂等结果保存失败",e);}}
}
