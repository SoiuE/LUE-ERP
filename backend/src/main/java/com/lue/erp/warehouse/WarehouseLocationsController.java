package com.lue.erp.warehouse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/warehouse-locations")
public class WarehouseLocationsController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final ObjectMapper json;

    public WarehouseLocationsController(JdbcTemplate db, AuthService auth, ObjectMapper json) {
        this.db = db; this.auth = auth; this.json = json;
    }

    public record CapacityBatch(long warehouseId,List<Long> ids,java.math.BigDecimal capacity,boolean clear) {}

    @PostMapping("/capacity") @Transactional
    public ApiResponse<Map<String,Object>> capacity(@RequestBody CapacityBatch batch,
            @AuthenticationPrincipal AuthUser user,HttpServletRequest req){
        manage(user);
        stockView(user);
        warehouse(batch.warehouseId(),true);
        if(batch.ids()==null || batch.ids().isEmpty() || batch.ids().size()>1000 ||
                batch.ids().stream().anyMatch(Objects::isNull) || new HashSet<>(batch.ids()).size()!=batch.ids().size())
            throw new IllegalArgumentException("请选择 1 至 1000 个不同库位");
        if(batch.clear()!=(batch.capacity()==null)) throw new IllegalArgumentException("请指定容量或明确选择取消限制");
        BinCapacity.validate(batch.capacity());
        Map<String,Object> previous=new LinkedHashMap<>();
        for(long id:batch.ids().stream().sorted().toList()){
            var rows=db.queryForList("SELECT location_code,capacity_qty FROM warehouse_locations WHERE id=? AND warehouse_id=? AND status='ACTIVE' FOR UPDATE",id,batch.warehouseId());
            if(rows.isEmpty())throw new IllegalArgumentException("存在停用或非本仓库位，请刷新");
            var row=rows.get(0);
            BinCapacity.requireUnreserved(db,id);
            if(!batch.clear() && BinCapacity.used(db,id,true).compareTo(batch.capacity())>0)
                throw new IllegalArgumentException(row.get("location_code")+" 的已有数量超过目标容量，整批未修改");
            previous.put(String.valueOf(id),row.get("capacity_qty"));
            db.update("UPDATE warehouse_locations SET capacity_qty=? WHERE id=?",batch.capacity(),id);
        }
        audit(user,req,"location.capacity","warehouse",batch.warehouseId(),Map.of("before",previous,"request",batch));
        return ApiResponse.ok(Map.of("count",previous.size()));
    }

    @GetMapping("/placement-preview")
    @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> placement(@RequestParam long warehouseId,@RequestParam long goodsId,
            @RequestParam java.math.BigDecimal quantity,@AuthenticationPrincipal AuthUser user){
        view(user);stockView(user);warehouse(warehouseId,true);good(goodsId);
        return ApiResponse.ok(suggest(db,warehouseId,goodsId,quantity));
    }

    static Map<String,Object> suggest(JdbcTemplate db,long warehouseId,long goodsId,java.math.BigDecimal quantity){
        BinCapacity.validate(quantity);
        var candidates=db.queryForList("""
            SELECT l.id,l.location_code code,l.capacity_qty capacity,
              CASE WHEN a.node_code='RC' THEN 1
                   WHEN EXISTS(SELECT 1 FROM warehouse_goods_location_assignments t
                     WHERE t.location_id=l.id AND t.warehouse_goods_id=g.id AND t.status='ACTIVE')
                     OR EXISTS(SELECT 1 FROM warehouse_goods_location_balances b WHERE b.location_id=l.id
                       AND b.warehouse_goods_id=g.id AND b.available_qty>0) THEN 2 ELSE 3 END priorityNo
            FROM warehouse_locations l
            JOIN warehouse_location_nodes v ON v.id=l.level_id
            JOIN warehouse_location_nodes s ON s.id=v.parent_id
            JOIN warehouse_location_nodes a ON a.id=s.parent_id
            JOIN warehouse_goods g ON g.id=?
            LEFT JOIN goods_code_issues i ON i.goods_id=g.id
            LEFT JOIN bh_slots z ON z.location_id=l.id
            LEFT JOIN bh_cards k ON k.live_location=l.id
            WHERE l.warehouse_id=? AND l.status='ACTIVE' AND l.capacity_qty IS NOT NULL
            AND ((a.node_code='RC' AND l.location_type='PRIMARY_PICK'
                 AND l.location_code=COALESCE(i.display_code,g.goods_code)
                 AND NOT EXISTS(SELECT 1 FROM warehouse_goods_location_assignments t
                   WHERE t.warehouse_id=l.warehouse_id AND t.warehouse_goods_id=g.id
                   AND t.is_primary_pick=TRUE AND t.status='ACTIVE' AND t.location_id<>l.id))
              OR (a.node_code='BH' AND l.location_type='STORAGE' AND (
                 (z.location_id IS NULL AND (NOT EXISTS(SELECT 1 FROM bh_slots q WHERE q.warehouse_id=l.warehouse_id)
                    OR EXISTS(SELECT 1 FROM warehouse_goods_location_assignments x WHERE x.location_id=l.id AND x.warehouse_goods_id=g.id AND x.status='ACTIVE')))
                 OR (k.state='ACTIVE' AND k.goods_id=g.id AND k.override_reason IS NULL)
                 OR (z.location_id IS NOT NULL AND k.id IS NULL
                    AND COALESCE(i.display_code,g.goods_code) REGEXP CONCAT('^',z.category,'-[0-9]{4,9}$')
                    AND CAST(SUBSTRING_INDEX(COALESCE(i.display_code,g.goods_code),'-',-1) AS UNSIGNED) BETWEEN z.first_no AND z.last_no))))
            AND NOT EXISTS(SELECT 1 FROM warehouse_goods_location_assignments t
              WHERE t.location_id=l.id AND t.status='ACTIVE' AND t.warehouse_goods_id<>g.id)
            AND NOT EXISTS(SELECT 1 FROM warehouse_goods_location_balances b WHERE b.location_id=l.id
              AND (b.abnormal_qty<>0 OR b.available_qty<0 OR (b.warehouse_goods_id<>g.id
              AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.pending_putaway_qty<>0))))
            AND NOT EXISTS(SELECT 1 FROM warehouse_location_task_claims c WHERE c.location_id=l.id AND c.status='OPEN')
            ORDER BY priorityNo,COALESCE((SELECT MIN(ABS(o.slot_no-z.slot_no))
                FROM bh_slots o JOIN bh_cards b ON b.live_location=o.location_id
                WHERE o.warehouse_id=z.warehouse_id AND o.shelf_code=z.shelf_code AND o.level_no=z.level_no
                AND b.goods_id=g.id AND b.state='ACTIVE'),1000),z.slot_no,l.location_code
            """,goodsId,warehouseId);
        var remaining=quantity;
        List<Map<String,Object>> lines=new ArrayList<>();
        for(var row:candidates){
            long id=((Number)row.get("id")).longValue();
            var free=((java.math.BigDecimal)row.get("capacity")).subtract(BinCapacity.used(db,id,false));
            if(free.signum()<=0)continue;
            var put=remaining.min(free);
            lines.add(Map.of("locationId",id,"code",row.get("code"),"priority",row.get("priorityNo"),"free",free,"quantity",put));
            remaining=remaining.subtract(put);
            if(remaining.signum()==0)break;
        }
        return Map.of("lines",lines,"remaining",remaining);
    }

    public record Segment(int first,int last,int slots){}
    public record BhPlan(long warehouseId,String category,String shelf,List<Segment> levels,java.math.BigDecimal capacity){}

    @PostMapping("/bh-plan") @Transactional
    public ApiResponse<Map<String,Object>> bhPlan(@RequestBody BhPlan plan,@RequestParam boolean save,
            @AuthenticationPrincipal AuthUser user,HttpServletRequest req){
        manage(user);
        long wh=plan.warehouseId();
        if(save)db.queryForList("SELECT id FROM warehouses WHERE id=? FOR UPDATE",wh);
        warehouse(wh,true);
        String category=code(plan.category(),16,"品类"),shelf=code(plan.shelf(),32,"货架");
        if(!category.matches("[A-Z][A-Z0-9]*")||!shelf.matches("[A-Z0-9]+(-[A-Z0-9]+)*")
            ||db.queryForList("SELECT id FROM goods_categories WHERE code=? AND enabled=TRUE",category).isEmpty())
            throw new IllegalArgumentException("请填写已启用品类和货架编码，例如 TZ、TZ-A");
        if(plan.levels()==null||plan.levels().isEmpty()||plan.levels().size()>100||plan.capacity()==null)
            throw new IllegalArgumentException("请设置 1 至 100 层和单箱容量");
        BinCapacity.validate(plan.capacity());
        Map<String,Long> ids=new HashMap<>();
        for(var n:db.queryForList("SELECT id,parent_key,node_code,node_name FROM warehouse_location_nodes WHERE warehouse_id=?"+(save?" FOR UPDATE":""),wh)){
            String key=n.get("parent_key")+"/"+n.get("node_code").toString().toUpperCase(Locale.ROOT);
            if(key.equals("0/BH")&&!ZONES.get("BH").equals(n.get("node_name")))throw new IllegalArgumentException("请先核查旧 BH 区域");
            ids.put(key,((Number)n.get("id")).longValue());
        }
        if(ids.containsKey(ids.get("0/BH")+"/"+shelf))throw new IllegalArgumentException("同仓备货架已存在，请使用新架号");
        var ranges=new ArrayList<Segment>();
        for(var row:db.queryForList("SELECT DISTINCT first_no,last_no FROM bh_slots WHERE warehouse_id=? AND category=?",wh,category))
            ranges.add(new Segment((int)row.get("first_no"),(int)row.get("last_no"),0));
        Set<String> taken=new HashSet<>(db.queryForList("""
            SELECT location_code FROM warehouse_locations WHERE warehouse_id=?
            UNION SELECT scan_code FROM warehouse_locations WHERE warehouse_id=? AND scan_code IS NOT NULL
            UNION SELECT issued_code FROM bh_cards WHERE warehouse_id=? AND issued_code IS NOT NULL
            """,String.class,wh,wh,wh));
        List<String> addresses=new ArrayList<>();
        int level=0;
        for(var row:plan.levels()){
            level++;
            if(row==null||row.first()<1||row.first()>row.last()||row.last()>999999999||row.slots()<1||row.slots()>500
                    ||addresses.size()+row.slots()>1000)throw new IllegalArgumentException("第 "+level+" 层范围或格数无效，每层最多 500 格，每批最多 1000 格");
            if(ranges.stream().anyMatch(r->r.first()<=row.last()&&row.first()<=r.last()))
                throw new IllegalArgumentException("第 "+level+" 层与已有号段重叠");
            ranges.add(row);
            for(int slot=1;slot<=row.slots();slot++){
                String address="BH-"+shelf+"-"+pad(level)+"-"+pad(slot);
                if(taken.contains(address)||address.matches("BH-[A-Z][A-Z0-9]*-[0-9]{4,9}-[0-9]+"))
                    throw new IllegalArgumentException("地址冲突或与箱码格式重复："+address);
                addresses.add(address);
            }
        }
        if(save){
            long area=rackNode(ids,wh,null,"AREA","BH",ZONES.get("BH"),user,req);
            long rack=rackNode(ids,wh,area,"SHELF",shelf,shelf+" 货架",user,req);
            int index=0;
            level=0;
            for(var row:plan.levels()){
                level++;
                long node=rackNode(ids,wh,rack,"LEVEL",pad(level),"第 "+level+" 层",user,req);
                for(int slot=1;slot<=row.slots();slot++){
                    String address=addresses.get(index++);
                    db.update("""
                        INSERT INTO warehouse_locations(warehouse_id,level_id,location_code,slot_code,location_name,scan_code,location_type,created_by,capacity_qty)
                        VALUES(?,?,?,?,?,?,'STORAGE',?,?)
                        """,wh,node,address,pad(slot),address,address,user.id(),plan.capacity());
                    db.update("""
                        INSERT INTO bh_slots(location_id,warehouse_id,address,category,shelf_code,level_no,slot_no,first_no,last_no)
                        VALUES(?,?,?,?,?,?,?,?,?)
                        """,lastId(),wh,address,category,shelf,level,slot,row.first(),row.last());
                }
            }
            audit(user,req,"location.bh.create","warehouse",wh,plan);
        }
        return ApiResponse.ok(Map.of("addresses",addresses));
    }

    @GetMapping("/bh-boxes")
    public ApiResponse<Map<String,Object>> boxes(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user){
        view(user);warehouse(warehouseId,false);
        return ApiResponse.ok(Map.of("items",db.queryForList("""
            SELECT z.address,z.category,z.shelf_code shelf,z.level_no tier,z.first_no lowNo,z.last_no highNo,
                   l.status,l.capacity_qty capacity,c.id cardId,c.display_code product,c.sequence_no seq,c.box_code label,c.state,c.override_reason reason
            FROM bh_slots z JOIN warehouse_locations l ON l.id=z.location_id
            LEFT JOIN bh_cards c ON c.live_location=z.location_id
            WHERE z.warehouse_id=? ORDER BY z.shelf_code,z.level_no,z.slot_no
            """,warehouseId)));
    }

    @PostMapping("/bh-cards/{id}/release") @Transactional
    public ApiResponse<Map<String,Object>> release(@PathVariable long id,@AuthenticationPrincipal AuthUser user,HttpServletRequest req){
        manage(user);stockView(user);
        var cards=db.queryForList("""
            SELECT c.location_id,c.warehouse_id,c.goods_id,c.box_code,z.address FROM bh_cards c
            JOIN bh_slots z ON z.location_id=c.location_id JOIN warehouse_locations l ON l.id=z.location_id
            WHERE c.id=? AND c.state='ACTIVE' AND c.box_code=l.location_code AND c.box_code=l.scan_code FOR UPDATE
            """,id);
        if(cards.isEmpty())throw new IllegalArgumentException("箱签已变化，请刷新");
        var card=cards.get(0);
        long loc=(long)card.get("location_id");
        warehouse((long)card.get("warehouse_id"),true);
        if(!db.queryForList("SELECT id FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN' FOR UPDATE",loc).isEmpty())
            throw new IllegalArgumentException("箱内仍有未完成任务");
        if(!db.queryForList("""
            SELECT id FROM warehouse_goods_location_balances WHERE location_id=?
            AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0) FOR UPDATE
            """,loc).isEmpty()||!db.queryForList("SELECT material_id FROM package_location_balances WHERE location_id=? AND available_qty<>0 FOR UPDATE",loc).isEmpty())
            throw new IllegalArgumentException("请先清空箱内库存并核对锁定量");
        db.update("UPDATE warehouse_goods_location_assignments SET status='INACTIVE' WHERE location_id=? AND warehouse_goods_id=? AND status='ACTIVE'",loc,card.get("goods_id"));
        db.update("UPDATE warehouse_locations SET location_code=?,scan_code=? WHERE id=?",card.get("address"),card.get("address"),loc);
        db.update("UPDATE bh_cards SET state='RELEASED',closed_at=NOW(6) WHERE id=?",id);
        audit(user,req,"location.bh.release","bh_card",id,card);
        return ApiResponse.ok(Map.of("released",true));
    }

    public record RackPlan(long warehouseId,String area,String shelf,String category,long start,long end,
                           List<Integer> widths,boolean topDown,boolean rightFirst,java.math.BigDecimal capacity) {
        public RackPlan(long warehouseId,String area,String shelf,String category,long start,long end,
                        List<Integer> widths,boolean topDown,boolean rightFirst){
            this(warehouseId,area,shelf,category,start,end,widths,topDown,rightFirst,null);
        }
    }
    public record Cell(String code,String address,int level,int slot,String state) {}
    private static final Map<String,String> ZONES=LocationRules.ZONES;

    @PostMapping("/rack-plan")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Map<String,Object>> rackPlan(@RequestBody RackPlan plan,
            @RequestParam(defaultValue="false") boolean save,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);
        long wid=plan.warehouseId();
        String area=code(plan.area(),2,"区域"),shelf=code(plan.shelf(),32,"货架"),category=code(plan.category(),16,"品类");
        var widths=plan.widths();
        if(!ZONES.containsKey(area) || !shelf.matches("[A-Z0-9]+(-[A-Z0-9]+)*") ||
                !category.matches("[A-Z][A-Z0-9]*") || plan.start()<1 || plan.end()<plan.start() || plan.end()>999999999L
                || widths==null || widths.isEmpty() || widths.size()>100 ||
                widths.stream().anyMatch(n->n==null || n<1 || n>500) || widths.stream().mapToInt(Integer::intValue).sum()>1000)
            throw new IllegalArgumentException("请检查区域、货架、品类和号段，每次最多 100 层、每层 500 格、合计 1000 格");
        if(save) db.queryForList("SELECT id FROM warehouses WHERE id=? FOR UPDATE",wid);
        warehouse(wid,true);
        if("RC".equals(area) && db.queryForList("SELECT id FROM goods_categories WHERE code=? AND enabled=TRUE",category).isEmpty())
            throw new IllegalArgumentException("请先在仓库货品中启用对应品类");
        BinCapacity.validate(plan.capacity());
        String type=LocationRules.type(area);
        var nodes=db.queryForList("""
            SELECT id,parent_key,node_code,node_name FROM warehouse_location_nodes WHERE warehouse_id=?
            """+(save?" FOR UPDATE":""),wid);
        Map<String,Long> ids=new HashMap<>();
        for(var node:nodes){
            String key=node.get("parent_key")+"/"+node.get("node_code").toString().toUpperCase(Locale.ROOT);
            if(key.equals("0/"+area) && !ZONES.get(area).equals(node.get("node_name")))
                throw new IllegalArgumentException("已有同编码区域，请先核对区域名称与用途");
            ids.put(key,((Number)node.get("id")).longValue());
        }
        var locations=db.queryForList("""
            SELECT level_id,slot_code,location_code,scan_code,location_type,status
            FROM warehouse_locations WHERE warehouse_id=?
            """+(save?" FOR UPDATE":""),wid);
        Set<String> occupied=new HashSet<>();
        Map<String,Map<String,Object>> positions=new HashMap<>();
        for(var row:locations){
            occupied.add(row.get("location_code").toString().toUpperCase(Locale.ROOT));
            occupied.add(Objects.toString(row.get("scan_code"),"").toUpperCase(Locale.ROOT));
            positions.put(row.get("level_id")+"/"+row.get("slot_code"),row);
        }
        if("BH".equals(area)&&!db.queryForList("SELECT location_id FROM bh_slots WHERE warehouse_id=? LIMIT 1",wid).isEmpty())
            throw new IllegalArgumentException("请使用备货箱分段建架");
        List<Cell> cells=new ArrayList<>();
        long serial=plan.start();
        int added=0;
        for(int index=0;index<widths.size() && serial<=plan.end();index++){
            int level=plan.topDown()?widths.size()-index:index+1;
            int width=widths.get(level-1);
            String levelCode=pad(level);
            Long root=ids.get("0/"+area),rack=ids.get(root+"/"+shelf),levelId=ids.get(rack+"/"+levelCode);
            for(int col=0;col<width && serial<=plan.end();col++,serial++){
                int slot=plan.rightFirst()?width-col:col+1;
                String address=area+"-"+shelf+"-"+levelCode+"-"+pad(slot);
                String label=("RC".equals(area)?category:area+"-"+category)+"-"+String.format(Locale.ROOT,"%04d",serial);
                var at=positions.get(levelId+"/"+pad(slot));
                String state="可新增";
                if(at!=null){
                    state="INACTIVE".equals(at.get("status"))?"已停用":
                        label.equals(at.get("location_code")) && type.equals(at.get("location_type"))?"已建":"位置冲突";
                } else if(occupied.contains(label)) state="编码冲突";
                if(save && state.equals("可新增")){
                    root=rackNode(ids,wid,null,"AREA",area,ZONES.get(area),user,req);
                    rack=rackNode(ids,wid,root,"SHELF",shelf,shelf+" 货架",user,req);
                    levelId=rackNode(ids,wid,rack,"LEVEL",levelCode,"第 "+level+" 层",user,req);
                    db.update("""
                        INSERT INTO warehouse_locations(warehouse_id,level_id,location_code,slot_code,location_name,scan_code,location_type,created_by,capacity_qty)
                        VALUES (?,?,?,?,?,?,?,?,?)
                        """,wid,levelId,label,pad(slot),address,label,type,user.id(),plan.capacity());
                    added++;
                    state="已建";
                }
                cells.add(new Cell(label,address,level,slot,state));
            }
        }
        if(save && added>0) audit(user,req,"location.rack.create","warehouse",wid,Map.of("plan",plan,"cells",cells));
        return ApiResponse.ok(Map.of("cells",cells,"added",added,"remaining",plan.end()-serial+1,"next",serial));
    }

    private static String pad(int number){return String.format(Locale.ROOT,"%02d",number);}

    private long rackNode(Map<String,Long> ids,long warehouse,Long parent,String kind,String code,String name,
                          AuthUser user,HttpServletRequest req){
        String key=Objects.requireNonNullElse(parent,0L)+"/"+code;
        return ids.computeIfAbsent(key,k->{
            Map<String,Object> input=new HashMap<>(Map.of("warehouseId",warehouse,"nodeKind",kind,"nodeCode",code,"nodeName",name));
            input.put("parentId",parent);
            return ((Number)createNode(input,user,req).data().get("id")).longValue();
        });
    }

    @GetMapping("/warehouses")
    public ApiResponse<Map<String,Object>> warehouses(@AuthenticationPrincipal AuthUser user) {
        lookupView(user);
        return ApiResponse.ok(Map.of("warehouses",db.queryForList("SELECT id,warehouse_code warehouseCode,warehouse_name warehouseName,status,is_default isDefault FROM warehouses ORDER BY is_default DESC,warehouse_code")));
    }

    @GetMapping("/goods")
    public ApiResponse<Map<String,Object>> goods(@AuthenticationPrincipal AuthUser user) {
        lookupView(user);
        return ApiResponse.ok(Map.of("goods",db.queryForList("SELECT id,goods_code goodsCode,goods_name goodsName,specification,unit,status FROM warehouse_goods WHERE is_deleted=FALSE ORDER BY goods_code LIMIT 1000")));
    }

    @GetMapping("/nodes")
    public ApiResponse<Map<String,Object>> nodes(@RequestParam long warehouseId,@AuthenticationPrincipal AuthUser user) {
        lookupView(user); warehouse(warehouseId,false);
        return ApiResponse.ok(Map.of("nodes",db.queryForList("SELECT n.id,n.parent_id parentId,n.node_kind nodeKind,n.node_code nodeCode,n.node_name nodeName FROM warehouse_location_nodes n WHERE n.warehouse_id=? ORDER BY FIELD(n.node_kind,'AREA','SHELF','LEVEL'),n.node_code",warehouseId)));
    }

    @PostMapping("/nodes") @Transactional
    public ApiResponse<Map<String,Object>> createNode(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user); long warehouseId=number(body.get("warehouseId"),"仓库"); warehouse(warehouseId,true);
        String kind=choice(body.get("nodeKind"),"层级","AREA","SHELF","LEVEL");
        Long parent=optionalNumber(body.get("parentId"));
        if("AREA".equals(kind) && parent!=null)throw new IllegalArgumentException("区域不能设置父级");
        if(!"AREA".equals(kind)){
            if(parent==null)throw new IllegalArgumentException("请先选择父级区域或货架");
            String expected="SHELF".equals(kind)?"AREA":"SHELF";
            String actual=db.query("SELECT node_kind FROM warehouse_location_nodes WHERE warehouse_id=? AND id=?",rs->rs.next()?rs.getString(1):null,warehouseId,parent);
            if(!expected.equals(actual))throw new IllegalArgumentException("层级关系错误："+kind+" 的父级必须是 "+expected);
        }
        String code=code(body.get("nodeCode"),40,"层级编码"), name="SHELF".equals(kind)&&Objects.toString(body.get("nodeName"),"").isBlank()?code:required(body.get("nodeName"),120,"层级名称");
        if("AREA".equals(kind))LocationRules.type(code);
        db.update("INSERT INTO warehouse_location_nodes(warehouse_id,parent_id,node_kind,node_code,node_name) VALUES (?,?,?,?,?)",warehouseId,parent,kind,code,name);
        long id=lastId(); audit(user,req,"location.node.create","warehouse_location_node",id,body);
        return ApiResponse.ok(Map.of("id",id));
    }

    @PutMapping("/nodes/{id}") @Transactional
    public ApiResponse<Map<String,Object>> updateNode(@PathVariable long id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user); Map<String,Object> before=db.queryForMap("SELECT id,warehouse_id warehouseId,parent_id parentId,node_kind nodeKind,node_code nodeCode,node_name nodeName FROM warehouse_location_nodes WHERE id=? FOR UPDATE",id);
        String code=code(body.get("nodeCode"),40,"层级编码"), name=required(body.get("nodeName"),120,"层级名称");
        if("AREA".equals(before.get("nodeKind"))&&!code.equals(before.get("nodeCode")))throw new IllegalArgumentException("区域编码决定库存用途，禁止直接更名，请按迁移清单处理");
        if(!db.queryForList("SELECT z.location_id FROM bh_slots z JOIN warehouse_locations l ON l.id=z.location_id JOIN warehouse_location_nodes v ON v.id=l.level_id WHERE v.id=? OR v.parent_id=? LIMIT 1 FOR UPDATE",id,id).isEmpty())
            throw new IllegalArgumentException("已建备货架和层不可改名");
        db.update("UPDATE warehouse_location_nodes SET node_code=?,node_name=? WHERE id=?",code,name,id);
        audit(user,req,"location.node.update","warehouse_location_node",id,Map.of("before",before,"after",body));
        return ApiResponse.ok(Map.of("updated",true));
    }

    @GetMapping
    public ApiResponse<Map<String,Object>> locations(@RequestParam long warehouseId,@RequestParam(required=false) Long goodsId,
            @RequestParam(required=false) String q,@RequestParam(required=false) String status,@AuthenticationPrincipal AuthUser user) {
        lookupView(user); warehouse(warehouseId,false);
        String totals=auth.hasPermission(user.id(),"warehouse.location_stock.view")?
            "COALESCE(CASE WHEN l.zone_code='BC' THEN (SELECT SUM(b.available_qty) FROM package_location_balances b WHERE b.location_id=l.id) ELSE (SELECT SUM(b.available_qty+b.locked_qty+b.pending_putaway_qty+b.abnormal_qty) FROM warehouse_goods_location_balances b WHERE b.location_id=l.id) END,0)":"NULL";
        String codes=auth.hasPermission(user.id(),"warehouse.locations.view")?"(SELECT GROUP_CONCAT(g.goods_code ORDER BY g.goods_code SEPARATOR ', ') FROM warehouse_goods_location_assignments x JOIN warehouse_goods g ON g.id=x.warehouse_goods_id WHERE x.location_id=l.id AND x.status='ACTIVE')":"NULL";
        StringBuilder sql=new StringBuilder("SELECT l.id,l.bin_use binUse,"+totals+" physicalQty,"+codes+" assignedCodes,l.capacity_qty capacityQty,l.warehouse_id warehouseId,l.level_id levelId,l.location_code locationCode,l.slot_code slotCode,l.location_name locationName,l.scan_code scanCode,l.location_type locationType,l.status,l.note, a.node_code areaCode,a.node_name areaName,s.node_code shelfCode,s.node_name shelfName,v.node_code levelCode,v.node_name levelName FROM warehouse_location_policy l JOIN warehouse_location_nodes v ON v.id=l.level_id JOIN warehouse_location_nodes s ON s.id=v.parent_id JOIN warehouse_location_nodes a ON a.id=s.parent_id WHERE l.warehouse_id=?");
        List<Object> args=new ArrayList<>();args.add(warehouseId);
        if(goodsId!=null){sql.append(" AND EXISTS (SELECT 1 FROM warehouse_goods_location_assignments x WHERE x.location_id=l.id AND x.warehouse_goods_id=? AND x.status='ACTIVE')");args.add(goodsId);}
        if(q!=null&&!q.isBlank()){
            sql.append(" AND CONCAT_WS(' ',l.location_code,l.scan_code,l.location_name,l.slot_code,a.node_code,a.node_name,s.node_code,s.node_name,v.node_code,v.node_name,(SELECT w.warehouse_name FROM warehouses w WHERE w.id=l.warehouse_id),(SELECT w.warehouse_code FROM warehouses w WHERE w.id=l.warehouse_id),CONCAT_WS(' / ',(SELECT w.warehouse_name FROM warehouses w WHERE w.id=l.warehouse_id),COALESCE(NULLIF(a.node_name,''),a.node_code),COALESCE(NULLIF(s.node_name,''),s.node_code),COALESCE(NULLIF(v.node_name,''),v.node_code),CONCAT(l.slot_code,'位'))) LIKE ?");
            args.add("%"+q.trim()+"%");
        }
        if(status!=null&&!status.isBlank()){sql.append(" AND l.status=?");args.add(choice(status,"状态","ACTIVE","INACTIVE"));}
        sql.append(" ORDER BY l.location_code LIMIT 1000");
        return ApiResponse.ok(Map.of("locations",db.queryForList(sql.toString(),args.toArray())));
    }

    @PostMapping @Transactional
    public ApiResponse<Map<String,Object>> createLocation(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user); long warehouseId=number(body.get("warehouseId"),"仓库"),levelId=number(body.get("levelId"),"层");warehouse(warehouseId,true);level(warehouseId,levelId);
        String locationCode=code(body.get("locationCode"),80,"库位编码"),slotCode=code(body.get("slotCode"),40,"位编码");
        String type=LocationRules.derive(db,levelId,body.get("locationType"));
        ReserveBoxes.checkCodes(db,warehouseId,levelId,locationCode,scanCode(body,locationCode,null));
        db.update("INSERT INTO warehouse_locations(warehouse_id,level_id,location_code,slot_code,location_name,scan_code,location_type,note,created_by) VALUES (?,?,?,?,?,?,?,?,?)",warehouseId,levelId,locationCode,slotCode,optional(body.get("locationName"),120,"库位名称"),scanCode(body,locationCode,null),type,optional(body.get("note"),1000,"备注"),user.id());
        long id=lastId();audit(user,req,"location.create","warehouse_location",id,body);return ApiResponse.ok(Map.of("id",id));
    }

    @PutMapping("/{id}") @Transactional
    public ApiResponse<Map<String,Object>> updateLocation(@PathVariable long id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);Map<String,Object> before=lockedLocation(id);BinCapacity.requireUnreserved(db,id);long warehouseId=((Number)before.get("warehouseId")).longValue();
        long levelId=number(body.get("levelId"),"层");level(warehouseId,levelId);
        String type=LocationRules.derive(db,levelId,body.get("locationType"));
        ReserveBoxes.unmanaged(db,id);
        String newCode=code(body.get("locationCode"),80,"库位编码");
        ReserveBoxes.checkCodes(db,warehouseId,levelId,newCode,scanCode(body,newCode,before));
        String slotCode=code(body.get("slotCode"),40,"位编码");
        if(levelId!=((Number)before.get("levelId")).longValue() || !slotCode.equals(before.get("slotCode"))
                || !type.equals(before.get("locationType")) || !code(body.get("locationCode"),80,"库位编码").equals(before.get("locationCode"))){
            if(!db.queryForList("SELECT id FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE' FOR UPDATE",id).isEmpty()
              || !db.queryForList("SELECT material_id FROM package_location_balances WHERE location_id=? AND available_qty<>0 FOR UPDATE",id).isEmpty())
                throw new IllegalArgumentException("请先核清库位绑定和包材余额，再调整位置或用途");
            Long balances=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE location_id=? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0)",Long.class,id);
            Long tasks=db.queryForObject("SELECT COUNT(*) FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN'",Long.class,id);
            if((balances!=null&&balances>0)||(tasks!=null&&tasks>0))throw new IllegalArgumentException("该库位有数量或未完成任务，不能变更实体层/位；请先通过业务单据处理库存并完成任务");
        }
        if(!"PRIMARY_PICK".equals(type) && !db.queryForList("SELECT id FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE' AND is_primary_pick=TRUE LIMIT 1",id).isEmpty())throw new IllegalArgumentException("库位仍是货品主拣货位，请先变更货品绑定");
        db.update("UPDATE warehouse_locations SET level_id=?,location_code=?,slot_code=?,location_name=?,scan_code=?,location_type=?,note=? WHERE id=?",levelId,code(body.get("locationCode"),80,"库位编码"),slotCode,optional(body.get("locationName"),120,"库位名称"),scanCode(body,code(body.get("locationCode"),80,"库位编码"),before),type,optional(body.get("note"),1000,"备注"),id);
        audit(user,req,"location.update","warehouse_location",id,Map.of("before",before,"after",body));return ApiResponse.ok(Map.of("updated",true));
    }

    @PostMapping("/{id}/deactivate") @Transactional
    public ApiResponse<Map<String,Object>> deactivate(@PathVariable long id,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);Map<String,Object> location=lockedLocation(id);if("INACTIVE".equals(location.get("status")))return ApiResponse.ok(Map.of("deactivated",true));
        Long occupied=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE location_id=? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0)",Long.class,id);
        if(!db.queryForList("SELECT material_id FROM package_location_balances WHERE location_id=? AND available_qty<>0 FOR UPDATE",id).isEmpty())throw new IllegalArgumentException("仍有包材库存，不能停用");
        if(occupied!=null&&occupied>0)throw new IllegalArgumentException("该库位仍有库存或锁定/待上架/异常数量，请先通过有来源单据的移库或调整处理，再停用");
        Long tasks=db.queryForObject("SELECT COUNT(*) FROM warehouse_location_task_claims WHERE location_id=? AND status='OPEN'",Long.class,id);
        if(tasks!=null&&tasks>0)throw new IllegalArgumentException("该库位仍有未完成任务，请先完成或取消任务，再停用");
        Long bindings=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_assignments WHERE location_id=? AND status='ACTIVE'",Long.class,id);
        if(bindings!=null&&bindings>0)throw new IllegalArgumentException("该库位仍绑定仓库货品，请先解除或改配货品库位，再停用");
        db.update("UPDATE warehouse_locations SET status='INACTIVE' WHERE id=?",id);
        audit(user,req,"location.deactivate","warehouse_location",id,location);return ApiResponse.ok(Map.of("deactivated",true));
    }

    @PostMapping("/{id}/activate") @Transactional
    public ApiResponse<Map<String,Object>> activate(@PathVariable long id,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);Map<String,Object> location=lockedLocation(id);warehouse(((Number)location.get("warehouseId")).longValue(),true);
        db.update("UPDATE warehouse_locations SET status='ACTIVE' WHERE id=?",id);
        audit(user,req,"location.activate","warehouse_location",id,location);return ApiResponse.ok(Map.of("activated",true));
    }

    @GetMapping("/assignments")
    public ApiResponse<Map<String,Object>> assignments(@RequestParam long warehouseId,@RequestParam(required=false) Long goodsId,@AuthenticationPrincipal AuthUser user) {
        view(user);warehouse(warehouseId,false);
        String sql="SELECT x.id,x.warehouse_id warehouseId,x.warehouse_goods_id warehouseGoodsId,g.goods_code goodsCode,g.goods_name goodsName,x.location_id locationId,l.location_code locationCode,l.location_type locationType,x.is_primary_pick isPrimaryPick,x.status FROM warehouse_goods_location_assignments x JOIN warehouse_goods g ON g.id=x.warehouse_goods_id JOIN warehouse_locations l ON l.id=x.location_id WHERE x.warehouse_id=?"+(goodsId==null?"":" AND x.warehouse_goods_id=?")+" ORDER BY g.goods_code,x.is_primary_pick DESC,l.location_code LIMIT 1000";
        return ApiResponse.ok(Map.of("assignments",goodsId==null?db.queryForList(sql,warehouseId):db.queryForList(sql,warehouseId,goodsId)));
    }

    @PostMapping("/assignments") @Transactional
    public ApiResponse<Map<String,Object>> assign(@RequestBody Map<String,Object> body,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);long warehouseId=number(body.get("warehouseId"),"仓库"),goodsId=number(body.get("warehouseGoodsId"),"货品"),locationId=number(body.get("locationId"),"库位");
        warehouse(warehouseId,true);good(goodsId);Map<String,Object> location=lockedLocation(locationId);BinCapacity.requireUnreserved(db,locationId);
        if(((Number)location.get("warehouseId")).longValue()!=warehouseId||!"ACTIVE".equals(location.get("status")))throw new IllegalArgumentException("请选择当前仓库的启用库位");
        db.queryForMap("SELECT id FROM warehouse_goods WHERE id=? FOR UPDATE",goodsId);
        boolean primary=LocationRules.primary(db,warehouseId,goodsId,locationId);
        Long existing=db.query("SELECT id FROM warehouse_goods_location_assignments WHERE warehouse_goods_id=? AND location_id=?",rs->rs.next()?rs.getLong(1):null,goodsId,locationId);
        long id;
        if(existing==null){db.update("INSERT INTO warehouse_goods_location_assignments(warehouse_id,warehouse_goods_id,location_id,is_primary_pick,created_by) VALUES (?,?,?,?,?)",warehouseId,goodsId,locationId,primary,user.id());id=lastId();}
        else{id=existing;db.update("UPDATE warehouse_goods_location_assignments SET status='ACTIVE',is_primary_pick=? WHERE id=?",primary,id);}
        audit(user,req,"location.assignment.save","warehouse_goods_location_assignment",id,body);return ApiResponse.ok(Map.of("id",id));
    }

    @PostMapping("/assignments/{id}/deactivate") @Transactional
    public ApiResponse<Map<String,Object>> unassign(@PathVariable long id,@AuthenticationPrincipal AuthUser user,HttpServletRequest req) {
        manage(user);Map<String,Object> before=db.queryForMap("SELECT id,warehouse_id warehouseId,warehouse_goods_id warehouseGoodsId,location_id locationId,status,is_primary_pick isPrimaryPick FROM warehouse_goods_location_assignments WHERE id=? FOR UPDATE",id);
        long locationId=((Number)before.get("locationId")).longValue(),goodsId=((Number)before.get("warehouseGoodsId")).longValue();
        ReserveBoxes.unmanaged(db,locationId);
        BinCapacity.requireUnreserved(db,locationId);
        Long occupied=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE warehouse_goods_id=? AND location_id=? AND (available_qty<>0 OR locked_qty<>0 OR pending_putaway_qty<>0 OR abnormal_qty<>0)",Long.class,goodsId,locationId);
        if(occupied!=null&&occupied>0)throw new IllegalArgumentException("该货品在此库位仍有数量，请先通过业务单据移库或调整，再解绑");
        db.update("UPDATE warehouse_goods_location_assignments SET status='INACTIVE',is_primary_pick=FALSE WHERE id=?",id);
        audit(user,req,"location.assignment.deactivate","warehouse_goods_location_assignment",id,before);return ApiResponse.ok(Map.of("deactivated",true));
    }

    @GetMapping("/stock-summary")
    public ApiResponse<Map<String,Object>> stockSummary(@RequestParam long warehouseId,@RequestParam(required=false) Long goodsId,@RequestParam(required=false) Long locationId,@AuthenticationPrincipal AuthUser user) {
        stockView(user);warehouse(warehouseId,false);
        String sql="SELECT g.id warehouseGoodsId,g.goods_code goodsCode,g.goods_name goodsName,g.unit,COUNT(b.id) balanceRows,MAX(p.id) pendingBalanceId,COALESCE(SUM(CASE WHEN l.status='ACTIVE' AND l.bin_use='GOODS' AND rt.id IS NULL THEN GREATEST(0,b.available_qty-COALESCE(op.held,0)) ELSE 0 END),0) availableQty,COALESCE(SUM(b.locked_qty+IF(rt.id IS NOT NULL AND l.bin_use='GOODS',GREATEST(0,b.available_qty),COALESCE(op.held,0))),0) lockedQty,COALESCE(SUM(b.pending_putaway_qty),0) pendingPutawayQty,COALESCE(SUM(b.abnormal_qty),0) abnormalQty,COALESCE(SUM(CASE WHEN b.position_status='HISTORICAL_UNLOCATED' THEN b.available_qty+b.locked_qty+b.pending_putaway_qty+b.abnormal_qty ELSE 0 END),0) historicalUnlocatedQty,"+(locationId==null?"COALESCE(MAX(p.pending_inbound_qty),0) pendingInboundQty,COALESCE(MAX(p.pending_outbound_qty),0) pendingOutboundQty":"0 pendingInboundQty,0 pendingOutboundQty")+" FROM warehouse_goods g LEFT JOIN warehouse_goods_location_balances b ON b.warehouse_goods_id=g.id AND b.warehouse_id=?"+(locationId==null?"":" AND b.location_id=?")+" LEFT JOIN warehouse_location_policy l ON l.id=b.location_id LEFT JOIN goods_retirements rt ON rt.live_goods=b.warehouse_goods_id LEFT JOIN open_goods_picks op ON op.warehouse_id=b.warehouse_id AND op.warehouse_goods_id=b.warehouse_goods_id AND op.location_id=b.location_id LEFT JOIN warehouse_goods_pending_balances p ON p.warehouse_goods_id=g.id AND p.warehouse_id=? WHERE g.is_deleted=FALSE"+(goodsId==null?"":" AND g.id=?")+(locationId==null?"":" AND b.id IS NOT NULL")+" GROUP BY g.id,g.goods_code,g.goods_name,g.unit ORDER BY g.goods_code LIMIT 1000";
        List<Object> args=new ArrayList<>();args.add(warehouseId);if(locationId!=null)args.add(locationId);args.add(warehouseId);if(goodsId!=null)args.add(goodsId);
        return ApiResponse.ok(Map.of("items",db.queryForList(sql,args.toArray()),"basis","LOCATION_AND_WAREHOUSE_PENDING_BALANCES","legacySkuStockIncluded",false));
    }

    @GetMapping("/stock-details")
    public ApiResponse<Map<String,Object>> stockDetails(@RequestParam long warehouseId,@RequestParam(required=false) Long goodsId,@RequestParam(required=false) Long locationId,@AuthenticationPrincipal AuthUser user) {
        stockView(user);warehouse(warehouseId,false);
        String sql="SELECT b.id,b.warehouse_goods_id warehouseGoodsId,g.goods_code goodsCode,g.goods_name goodsName,g.unit,a.node_name areaName,b.location_id locationId,b.position_status positionStatus,CASE WHEN b.position_status='HISTORICAL_UNLOCATED' THEN '历史未定位' ELSE l.location_code END locationCode,l.location_type locationType,l.bin_use binUse,CASE WHEN l.status='ACTIVE' AND l.bin_use='GOODS' AND rt.id IS NULL THEN GREATEST(0,b.available_qty-COALESCE(op.held,0)) ELSE 0 END availableQty,b.available_qty recordedQty,b.locked_qty+IF(rt.id IS NOT NULL AND l.bin_use='GOODS',GREATEST(0,b.available_qty),COALESCE(op.held,0)) lockedQty,b.pending_putaway_qty pendingPutawayQty,b.abnormal_qty abnormalQty,b.updated_at updatedAt FROM warehouse_goods_location_balances b JOIN warehouse_goods g ON g.id=b.warehouse_goods_id LEFT JOIN warehouse_location_policy l ON l.id=b.location_id LEFT JOIN goods_retirements rt ON rt.live_goods=b.warehouse_goods_id LEFT JOIN open_goods_picks op ON op.warehouse_id=b.warehouse_id AND op.warehouse_goods_id=b.warehouse_goods_id AND op.location_id=b.location_id LEFT JOIN warehouse_location_nodes lv ON lv.id=l.level_id LEFT JOIN warehouse_location_nodes sh ON sh.id=lv.parent_id LEFT JOIN warehouse_location_nodes a ON a.id=sh.parent_id WHERE b.warehouse_id=?"+(goodsId==null?"":" AND b.warehouse_goods_id=?")+(locationId==null?"":" AND b.location_id=?")+" ORDER BY g.goods_code,b.position_status,b.location_id LIMIT 1000";
        List<Object> args=new ArrayList<>();args.add(warehouseId);if(goodsId!=null)args.add(goodsId);if(locationId!=null)args.add(locationId);
        var areas=goodsId==null?List.of():db.queryForList("""
            SELECT COALESCE(a.node_name,'历史未定位') areaName,
              SUM(b.available_qty+b.locked_qty+b.pending_putaway_qty+b.abnormal_qty) physicalQty,
              SUM(CASE WHEN l.status='ACTIVE' AND l.bin_use='GOODS' AND rt.id IS NULL THEN GREATEST(0,b.available_qty-COALESCE(op.held,0)) ELSE 0 END) pickQty,
              SUM(b.locked_qty+IF(rt.id IS NOT NULL AND l.bin_use='GOODS',GREATEST(0,b.available_qty),COALESCE(op.held,0))) lockedQty,SUM(b.pending_putaway_qty) pendingQty,SUM(b.abnormal_qty) abnormalQty
            FROM warehouse_goods_location_balances b JOIN warehouse_goods g ON g.id=b.warehouse_goods_id
            LEFT JOIN warehouse_location_policy l ON l.id=b.location_id LEFT JOIN goods_retirements rt ON rt.live_goods=b.warehouse_goods_id LEFT JOIN open_goods_picks op ON op.warehouse_id=b.warehouse_id AND op.warehouse_goods_id=b.warehouse_goods_id AND op.location_id=b.location_id
            LEFT JOIN warehouse_location_nodes lv ON lv.id=l.level_id
            LEFT JOIN warehouse_location_nodes sh ON sh.id=lv.parent_id
            LEFT JOIN warehouse_location_nodes a ON a.id=sh.parent_id
            WHERE b.warehouse_id=? AND b.warehouse_goods_id=? AND g.is_deleted=FALSE
            """+(locationId==null?"":" AND b.location_id=?")+" GROUP BY a.id,a.node_name ORDER BY a.id",args.toArray());
        return ApiResponse.ok(Map.of("items",db.queryForList(sql,args.toArray()),"areas",areas,"basis","LOCATION_BALANCES_ONLY","legacySkuStockIncluded",false));
    }

    private static String scanCode(Map<String,Object> body,String locationCode,Map<String,Object> before){
        if(!body.containsKey("scanCode") && before!=null && !Objects.equals(before.get("scanCode"),before.get("locationCode"))){
            String custom=Objects.toString(before.get("scanCode"),"");
            if(!custom.isBlank()) return custom;
        }
        String requested=optional(body.get("scanCode"),100,"扫码编码");
        return requested==null ? locationCode : requested;
    }

    private Map<String,Object> lockedLocation(long id){return db.queryForMap("SELECT id,warehouse_id warehouseId,level_id levelId,location_code locationCode,slot_code slotCode,location_name locationName,scan_code scanCode,location_type locationType,status,note FROM warehouse_locations WHERE id=? FOR UPDATE",id);}
    private void warehouse(long id,boolean active){String status=db.query("SELECT status FROM warehouses WHERE id=?",rs->rs.next()?rs.getString(1):null,id);if(status==null || active&&!"ACTIVE".equals(status))throw new IllegalArgumentException("仓库不存在或已停用");}
    private void good(long id){String status=db.query("SELECT status FROM warehouse_goods WHERE id=? AND is_deleted=FALSE",rs->rs.next()?rs.getString(1):null,id);if(!"ACTIVE".equals(status))throw new IllegalArgumentException("请选择启用的仓库货品");}
    private void level(long warehouseId,long id){String kind=db.query("SELECT node_kind FROM warehouse_location_nodes WHERE warehouse_id=? AND id=?",rs->rs.next()?rs.getString(1):null,warehouseId,id);if(!"LEVEL".equals(kind))throw new IllegalArgumentException("请选择当前仓库的层");}
    private void view(AuthUser user){auth.requirePermission(user.id(),"warehouse.locations.view");}
    private void lookupView(AuthUser user){if(!auth.hasPermission(user.id(),"warehouse.location_stock.view"))view(user);}
    private void manage(AuthUser user){view(user);auth.requirePermission(user.id(),"button.locations.manage");}
    private void stockView(AuthUser user){auth.requirePermission(user.id(),"warehouse.location_stock.view");}
    private long lastId(){return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));}
    private static long number(Object value,String label){try{long id=Long.parseLong(String.valueOf(value));if(id>0)return id;}catch(Exception ignored){}throw new IllegalArgumentException("请选择有效"+label);}
    private static Long optionalNumber(Object value){return value==null||String.valueOf(value).isBlank()?null:number(value,"父级");}
    private static String required(Object value,int max,String label){String s=Objects.toString(value,"").trim();if(s.isEmpty()||s.length()>max)throw new IllegalArgumentException(label+"必填且不能超过 "+max+" 字符");return s;}
    private static String optional(Object value,int max,String label){String s=Objects.toString(value,"").trim();if(s.length()>max)throw new IllegalArgumentException(label+"不能超过 "+max+" 字符");return s.isEmpty()?null:s;}
    private static String code(Object value,int max,String label){return required(value,max,label).toUpperCase(Locale.ROOT);}
    private static String choice(Object value,String label,String... choices){String s=Objects.toString(value,"");if(Arrays.asList(choices).contains(s))return s;throw new IllegalArgumentException("无效的"+label);}
    private void audit(AuthUser user,HttpServletRequest req,String action,String resource,long id,Object detail){try{db.update("INSERT INTO operation_logs(user_id,username,action,resource_type,resource_id,detail,ip_address,success) VALUES (?,?,?,?,?,CAST(? AS JSON),?,TRUE)",user.id(),user.username(),action,resource,String.valueOf(id),json.writeValueAsString(detail),req.getRemoteAddr());}catch(Exception e){throw new IllegalStateException("操作日志写入失败",e);}}
}
