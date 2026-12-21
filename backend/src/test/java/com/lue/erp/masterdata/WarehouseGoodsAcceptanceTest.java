package com.lue.erp.masterdata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.warehouse.WarehouseLocationsController;
import com.lue.erp.warehouse.WarehouseLocationsController.RackPlan;
import com.lue.erp.warehouse.WarehouseLocationsController.Cell;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.warehouse.ExceptionController.Decision;
import com.lue.erp.common.api.ApiExceptionHandler;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.core.MethodParameter;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Opt-in real MySQL acceptance checks. Never uses application.yml or an existing business DB. */
@EnabledIfEnvironmentVariable(named="LUE_COMPOSITION_TEST_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WarehouseGoodsAcceptanceTest {
    private JdbcTemplate db;
    private WarehouseGoodsController controller;
    private AuthUser admin, denied;
    private AnnotationConfigApplicationContext context;
    private Map<String,List<Map<String,Object>>> legacySnapshot;
    private MockMvc mvc;
    private final MockHttpServletRequest request=new MockHttpServletRequest();
    private int sequence;

    @Configuration @EnableTransactionManagement
    static class TestConfig {
        @Bean JdbcTemplate jdbc(DataSource ds){return new JdbcTemplate(ds);}
        @Bean DataSourceTransactionManager transactions(DataSource ds){return new DataSourceTransactionManager(ds);}
        @Bean AuthService auth(JdbcTemplate jdbc){return new AuthService(jdbc,new BCryptPasswordEncoder());}
        @Bean WarehouseLocationsController racks(JdbcTemplate db,AuthService auth){
            return new WarehouseLocationsController(db,auth,new ObjectMapper());
        }
        @Bean SalesSpecController sales(JdbcTemplate db,AuthService auth,WarehouseGoodsController goods){
            return new SalesSpecController(db,auth,goods,new com.lue.erp.mapping.ShopSkuMappingService(db,auth,new ObjectMapper()));
        }
        @Bean SelectionReviewController review(JdbcTemplate db,AuthService auth,WarehouseGoodsController goods,
                SalesSpecController sales,WarehouseLocationsController racks){
            return new SelectionReviewController(db,auth,goods,sales,racks,
                    new com.lue.erp.images.ImageAssetService(db,auth,new ObjectMapper(),null,null));
        }
        @Bean WarehouseGoodsController controller(JdbcTemplate jdbc,AuthService auth){return new WarehouseGoodsController(jdbc,auth,new ObjectMapper());}
    }

    @BeforeAll void initialize() {
        String url=System.getenv("LUE_COMPOSITION_TEST_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:33479/lue_composition_acceptance?"),"Only the dedicated loopback test instance is permitted");
        String schema="lue_composition_acceptance_"+Long.toUnsignedString(System.nanoTime());
        DriverManagerDataSource initial=new DriverManagerDataSource(url,"root","");
        new JdbcTemplate(initial).execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        DataSource ds=new DriverManagerDataSource(url.replace("/lue_composition_acceptance?","/"+schema+"?"),"root","");
        db=new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("11").cleanDisabled(true).load().migrate();
        db.update("INSERT INTO roles(id,code,name) VALUES (1,'ADMIN','Administrator')");
        db.update("INSERT INTO users(id,username,password_hash,display_name) VALUES (1,'acceptance','unused','Acceptance'),(2,'denied','unused','Denied')");
        db.update("INSERT INTO user_roles(user_id,role_id) VALUES (1,1)");
        for(String p:List.of("menu.imports","button.imports.manage","master.shops.view","master.skus.view","master.mappings.view","master.data.manage"))db.update("INSERT INTO permissions(code,name,type) VALUES (?,?,'API')",p,p);
        db.update("INSERT INTO role_permissions(role_id,permission_id) SELECT 1,id FROM permissions");
        db.update("INSERT INTO skus(id,internal_sku,product_name,purchase_price) VALUES (1,'LEGACY','Legacy SKU',12.3456)");
        // V19 intentionally clears retired SKU inventory. Seed the preservation fixture
        // on the deployed V24 baseline to test V25 and all later migrations.
        Flyway.configure().dataSource(ds).target("24").cleanDisabled(true).load().migrate();
        db.update("INSERT INTO inventory_stocks(sku_id,warehouse_id,available_qty,locked_qty,pending_inbound_qty,pending_outbound_qty,abnormal_qty) VALUES (1,1,-3.5000,2.0000,7.0000,1.0000,0.5000)");
        db.update("INSERT INTO sku_profit_daily(profit_date,sku_id,order_mode,sales_qty,purchase_cost,gross_profit) VALUES ('2026-10-01',1,'JIT',4,49.3824,9.1234)");
        db.update("INSERT INTO shops(id,shop_name,shop_identifier) VALUES (1,'First','A'),(2,'Second','B')");
        db.update("INSERT INTO shop_sku_mappings(shop_id,platform_sku,sku_id,status) VALUES (1,'Old Code',1,'INACTIVE'),(2,'oldcode',1,'ACTIVE')");
        legacySnapshot=snapshot();
        Flyway flyway=Flyway.configure().dataSource(ds).cleanDisabled(true).load();
        flyway.migrate(); flyway.validate();
        assertEquals(legacySnapshot,snapshot(),"New migrations must preserve every legacy business row");
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM warehouse_goods",Integer.class),"No guessed SKU to goods mapping");
        context=new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class,()->ds); context.register(TestConfig.class); context.refresh();
        controller=context.getBean(WarehouseGoodsController.class);
        AuthService auth=context.getBean(AuthService.class); admin=auth.loadUser(1);denied=auth.loadUser(2);
        request.setRemoteAddr("127.0.0.1");
        mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionHandler()).setCustomArgumentResolvers(new HandlerMethodArgumentResolver(){
            public boolean supportsParameter(MethodParameter p){return p.hasParameterAnnotation(AuthenticationPrincipal.class);}
            public Object resolveArgument(MethodParameter p,ModelAndViewContainer m,NativeWebRequest r,WebDataBinderFactory b){return admin;}
        }).build();
    }

    @Test void salesSpecsShareCompositionAndRollbackAsOne() {
        var sales=context.getBean(SalesSpecController.class);
        long category=((Number)controller.category(Map.of("code","SA","name","Sales"),admin,request).data().get("id")).longValue();
        long id=((Number)controller.createGoods(Map.of("categoryId",category,"requestKey",UUID.randomUUID().toString(),
                "goodsName","sample","unit","roll"),admin,request).data().get("id")).longValue();
        var labelCode=db.queryForObject("SELECT goods_code FROM warehouse_goods WHERE id=?",String.class,id);
        var labels=List.of(new WarehouseGoodsController.PrintedLabel(id,labelCode,labelCode));
        assertThrows(AccessDeniedException.class,()->controller.confirmLabels(labels,denied));
        assertThrows(IllegalArgumentException.class,()->controller.confirmLabels(List.of(new WarehouseGoodsController.PrintedLabel(id,labelCode,"wrong")),admin));
        assertEquals(1,controller.confirmLabels(labels,admin).data());
        assertNotNull(items(controller.goods(1,20,labelCode,null,admin).data(),"items").get(0).get("printedAt"));
        var a=new SalesSpecController.Shop(1,"a");
        var b=new SalesSpecController.Shop(2,"B");
        var input=new SalesSpecController.Input("2Rolls",BigDecimal.valueOf(2),List.of(a,b),"JIT");
        assertThrows(AccessDeniedException.class,()->sales.generate(id,input,denied,request));
        var bad=new SalesSpecController.Input("2Rolls",BigDecimal.valueOf(2),List.of(a,new SalesSpecController.Shop(2,"A")),"JIT");
        assertThrows(IllegalArgumentException.class,()->sales.generate(id,bad,admin,request));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM goods_sales_specs",Integer.class));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM shop_sku_prefixes",Integer.class));
        var result=sales.generate(id,input,admin,request).data();
        assertEquals("SA-0001-2ROLLS",result.get("internalSku"));
        assertEquals(List.of("A-SA-0001-2Rolls","B-SA-0001-2Rolls"),result.get("platformSkus"));
        assertEquals(result,sales.generate(id,input,admin,request).data());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM shop_sku_mappings WHERE sku_id=?",Integer.class,result.get("skuId")));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM sku_composition_items WHERE warehouse_goods_id=? AND quantity=2",Integer.class,id));
        assertThrows(IllegalArgumentException.class,()->sales.generate(id,new SalesSpecController.Input("2Rolls",BigDecimal.ONE,List.of(a),"JIT"),admin,request));
    }

    @Test void rackPreviewReservesNeitherInventoryNorSerialNumbers(){
        var racks=context.getBean(WarehouseLocationsController.class);
        var first=new RackPlan(1,"RC","TZ-A","TZ",1,50,List.of(10,10,10,10,10),false,false);
        assertThrows(AccessDeniedException.class,()->racks.rackPlan(first,true,denied,request));
        var before=db.queryForList("SELECT * FROM goods_categories");
        var cells=(List<?>)racks.rackPlan(first,false,admin,request).data().get("cells");
        assertEquals(new Cell("TZ-0017","RC-TZ-A-02-07",2,7,"可新增"),cells.get(16));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM warehouse_locations",Integer.class));
        assertEquals(50,racks.rackPlan(first,true,admin,request).data().get("added"));
        assertEquals(0,racks.rackPlan(first,true,admin,request).data().get("added"));
        assertEquals(50,db.queryForObject("SELECT COUNT(*) FROM warehouse_locations WHERE scan_code=location_code",Integer.class));
        long level=db.queryForObject("SELECT level_id FROM warehouse_locations WHERE location_code='TZ-0017'",Long.class);
        var manual=new HashMap<String,Object>(Map.of("warehouseId",1,"levelId",level,"locationCode","BOX-A","slotCode","99","locationType","STORAGE","scanCode","  "));
        assertThrows(IllegalArgumentException.class,()->racks.createLocation(manual,admin,request));
        manual.remove("locationType");
        long bin=((Number)racks.createLocation(manual,admin,request).data().get("id")).longValue();
        assertEquals("PRIMARY_PICK",db.queryForObject("SELECT location_type FROM warehouse_locations WHERE id=?",String.class,bin));
        String scan="SELECT scan_code FROM warehouse_locations WHERE id=?";
        assertEquals("BOX-A",db.queryForObject(scan,String.class,bin));
        manual.put("scanCode","Custom-13");
        racks.updateLocation(bin,manual,admin,request);
        manual.remove("scanCode");
        manual.put("locationCode","BOX-B");
        racks.updateLocation(bin,manual,admin,request);
        assertEquals("Custom-13",db.queryForObject(scan,String.class,bin));
        manual.put("scanCode","");
        racks.updateLocation(bin,manual,admin,request);
        assertEquals("BOX-B",db.queryForObject(scan,String.class,bin));
        var other=new RackPlan(1,"RC","TZ-B","TZ",50,100,List.of(8,10,12,10,10),false,false);
        var plan=racks.rackPlan(other,true,admin,request).data();
        assertEquals(49,plan.get("added"));
        assertEquals(1L,plan.get("remaining"));
        var saved=(List<?>)plan.get("cells");
        assertEquals(new Cell("TZ-0050","RC-TZ-B-01-01",1,1,"编码冲突"),saved.get(0));
        assertEquals(new Cell("TZ-0058","RC-TZ-B-02-01",2,1,"已建"),saved.get(8));
        assertEquals(before,db.queryForList("SELECT * FROM goods_categories"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances",Integer.class));
        for(String zone:List.of("BH","TT","PT","CC","TG")){
            var reverse=new RackPlan(1,zone,"A","TZ",1,1,List.of(1,3),true,true);
            var created=(List<?>)racks.rackPlan(reverse,true,admin,request).data().get("cells");
            assertEquals(new Cell(zone+"-TZ-0001",zone+"-A-02-03",2,3,"已建"),created.get(0));
        }
        racks.rackPlan(new RackPlan(1,"BH","B","TZ",2,2,List.of(1),false,false),true,admin,request);
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            long good=goods("test placement");
            db.update("UPDATE warehouse_goods SET goods_code='TZ-0017' WHERE id=?",good);
            var ids=db.queryForList("SELECT id FROM warehouse_locations WHERE location_code IN ('TZ-0017','BH-TZ-0001','BH-TZ-0002') ORDER BY location_code DESC",Long.class);
            var batch=new WarehouseLocationsController.CapacityBatch(1,ids,BigDecimal.valueOf(50),false);
            assertThrows(AccessDeniedException.class,()->racks.capacity(batch,denied,request));
            racks.capacity(batch,admin,request);
            db.update("INSERT INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status,available_qty) VALUES(1,?,?,'LOCATED',38)",good,ids.get(0));
            racks.assign(Map.of("warehouseId",1,"locationId",ids.get(1),"warehouseGoodsId",good,"isPrimaryPick",false),admin,request);
            var data=racks.placement(1,good,BigDecimal.valueOf(80),admin).data();
            var lines=(List<?>)data.get("lines");
            assertEquals(3,lines.size());
            assertEquals(List.of(12,50,18),lines.stream().map(x->((BigDecimal)((Map<?,?>)x).get("quantity")).intValueExact()).toList());
            assertTrue(lines.get(1).toString().contains("BH-TZ-0002"));
            var proc=new com.lue.erp.warehouse.GoodsProcurementController(db,context.getBean(AuthService.class),new ObjectMapper());
            for(String zone:List.of("DS","BC"))
                racks.rackPlan(new RackPlan(1,zone,"A","BIN",1,1,List.of(1),false,false,BigDecimal.valueOf(100)),true,admin,request);
            assertEquals(100,db.queryForObject("SELECT capacity_qty FROM warehouse_locations WHERE location_code='DS-BIN-0001'",Integer.class));
            long quarantine=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='TT-TZ-0001'",Long.class);
            db.update("UPDATE warehouse_locations SET location_type='STORAGE' WHERE id=?",quarantine);
            assertEquals("REVIEW",db.queryForObject("SELECT bin_use FROM warehouse_location_policy WHERE id=?",String.class,quarantine));
            assertThrows(IllegalArgumentException.class,()->racks.assign(Map.of("warehouseId",1,"locationId",quarantine,"warehouseGoodsId",good),admin,request));
            var options=(List<?>)proc.receiptLocations(1,admin).data().get("items");
            assertFalse(options.toString().contains("TT-TZ-0001"));
            assertFalse(options.toString().contains("BC-BIN-0001"));
            assertTrue(options.toString().contains("DS-BIN-0001"));
            assertThrows(IllegalArgumentException.class,()->new com.lue.erp.warehouse.GoodsStockService(db).outbound(1,good,quarantine,BigDecimal.ONE,1,"test",null,null,false));
            long from=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='DS-BIN-0001'",Long.class);
            db.update("INSERT INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status,pending_putaway_qty) VALUES(1,?,?,'LOCATED',80)",good,from);
            db.update("INSERT INTO warehouse_goods_costs(warehouse_id,warehouse_goods_id,quantity,total_cost,average_unit_cost,cost_status) VALUES(1,?,118,118,1,'ACTUAL')",good);
            Map<String,Object> payload=Map.of("warehouseId",1,"goodsId",good,"sourceLocationId",from,"idempotencyKey","t15");
            assertThrows(AccessDeniedException.class,()->proc.split(payload,denied));
            var tasks=(List<?>)proc.split(payload,admin).data().get("items");
            assertEquals(3,tasks.size());
            assertEquals(tasks,proc.split(payload,admin).data().get("items"));
            assertThrows(IllegalArgumentException.class,()->proc.putaway(Map.of("warehouseId",1,"goodsId",good,"sourceLocationId",from,"targetLocationId",ids.get(1),"quantity",1,"idempotencyKey","manual15"),admin));
            long firstId=((Number)((Map<?,?>)tasks.get(0)).get("id")).longValue();
            assertThrows(IllegalArgumentException.class,()->proc.closeSplit(firstId,"confirm",Map.of("scan","WRONG"),admin));
            for(int n=0;n<2;n++){
                var item=(Map<?,?>)tasks.get(n);
                long task=((Number)item.get("id")).longValue();
                proc.closeSplit(task,"confirm",Map.of("scan",item.get("code")),admin);
                proc.closeSplit(task,"confirm",Map.of("scan",item.get("code")),admin);
            }
            assertEquals(18,db.queryForObject("SELECT pending_putaway_qty FROM warehouse_goods_location_balances WHERE location_id=? AND warehouse_goods_id=?",Integer.class,from,good));
            assertEquals(100,db.queryForObject("SELECT SUM(available_qty) FROM warehouse_goods_location_balances WHERE warehouse_goods_id=?",Integer.class,good));
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_assignments WHERE warehouse_goods_id=? AND is_primary_pick=TRUE",Integer.class,good));
            assertThrows(IllegalArgumentException.class,()->com.lue.erp.warehouse.BinCapacity.requireRoom(db,1,ids.get(2),BigDecimal.ONE));
            var bins=(List<?>)racks.locations(1L,good,null,null,admin).data().get("locations");
            assertEquals(2,bins.size());
            assertTrue(bins.toString().contains("assignedCodes=TZ-0017"));
            assertTrue(bins.toString().contains("physicalQty=50"));
            assertThrows(IllegalArgumentException.class,()->racks.assign(Map.of("warehouseId",1,"locationId",ids.get(1),"warehouseGoodsId",goods("another")),admin,request));
            db.update("INSERT INTO warehouse_goods_location_balances(warehouse_id,warehouse_goods_id,location_id,position_status,available_qty) VALUES(1,?,?,'LOCATED',7)",good,quarantine);
            var summary=(List<?>)racks.stockSummary(1L,good,null,admin).data().get("items");
            assertEquals(100,((Number)((Map<?,?>)summary.get(0)).get("availableQty")).intValue());
            db.update("DELETE FROM warehouse_goods_location_balances WHERE warehouse_goods_id=? AND location_id=?",good,quarantine);
            var areas=(List<?>)racks.stockDetails(1,good,null,admin).data().get("areas");
            assertEquals(118,areas.stream().mapToInt(x->((Number)((Map<?,?>)x).get("physicalQty")).intValue()).sum());
            assertEquals(100,areas.stream().mapToInt(x->((Number)((Map<?,?>)x).get("pickQty")).intValue()).sum());
            proc.closeSplit(((Number)((Map<?,?>)tasks.get(2)).get("id")).longValue(),"cancel",Map.of(),admin);
            var exceptions=new com.lue.erp.warehouse.ExceptionController(db,context.getBean(AuthService.class));
            racks.rackPlan(new RackPlan(1,"CC","Q","BIN",12,12,List.of(1),false,false,BigDecimal.TEN),true,admin,request);
            racks.rackPlan(new RackPlan(1,"TG","Q","BIN",12,12,List.of(1),false,false,BigDecimal.TEN),true,admin,request);
            long cc=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='CC-BIN-0012'",Long.class);
            long tg=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='TG-BIN-0012'",Long.class);
            long balance=db.queryForObject("SELECT id FROM warehouse_goods_location_balances WHERE location_id=? AND warehouse_goods_id=?",Long.class,from,good);
            var isolate=new com.lue.erp.warehouse.ExceptionController.Action(1,"BIN",balance,"CC",cc,BigDecimal.TEN,"R1","test","isolate01","CC-BIN-0012");
            assertThrows(AccessDeniedException.class,()->exceptions.process(isolate,denied));
            long caseId=((Number)exceptions.process(isolate,admin).data().get("id")).longValue();
            assertEquals(caseId,exceptions.process(isolate,admin).data().get("id"));
            assertTrue(exceptions.list(1,admin).data().toString().contains("CC-BIN-0012"));
            racks.rackPlan(new RackPlan(1,"TG","R","BIN",13,13,List.of(1),false,false,BigDecimal.TEN),true,admin,request);
            long alt=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='TG-BIN-0013'",Long.class);
            var waiting=new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",caseId,"TG",alt,BigDecimal.TEN,"R35","hold","hold0035",null);
            assertThrows(AccessDeniedException.class,()->exceptions.reserve(waiting,denied));
            long held=((Number)exceptions.reserve(waiting,admin).data().get("id")).longValue();
            assertEquals(held,exceptions.reserve(waiting,admin).data().get("id"));
            assertEquals(10,db.queryForObject("SELECT remaining FROM exception_actions WHERE document_id=?",Integer.class,caseId));
            assertThrows(IllegalArgumentException.class,()->exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",caseId,"TG",tg,BigDecimal.ONE,"R35","busy","busy0035",null),admin));
            assertFalse(proc.qualityBins(1,admin).data().toString().contains("TG-BIN-0013"));
            exceptions.decide(held,"cancel",new Decision(1,1,null,null,null),admin);
            assertTrue(proc.qualityBins(1,admin).data().toString().contains("TG-BIN-0013"));
            var transfer=new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",caseId,"TG",tg,BigDecimal.ONE,"R1","return","transfer01",null);
            long reserved=((Number)exceptions.reserve(transfer,admin).data().get("id")).longValue();
            assertThrows(IllegalArgumentException.class,()->exceptions.decide(reserved,"move",new Decision(1,1,alt," ",null),admin));
            exceptions.decide(reserved,"move",new Decision(1,1,alt,"rack35",null),admin);
            assertTrue(exceptions.list(1,admin).data().toString().contains("rack35"));
            assertThrows(IllegalArgumentException.class,()->exceptions.decide(reserved,"confirm",new Decision(1,1,null,null,null),admin));
            var verify=new Decision(1,2,null,null,"TG-BIN-0013");
            long returnId=((Number)exceptions.decide(reserved,"confirm",verify,admin).data().get("id")).longValue();
            assertEquals(returnId,exceptions.decide(reserved,"confirm",verify,admin).data().get("id"));
            assertEquals(9,db.queryForObject("SELECT remaining FROM exception_actions WHERE document_id=?",Integer.class,caseId));
            exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",returnId,"SEND",null,BigDecimal.ONE,"R1/SF","sent","send0001",null,"SF1",false),admin);
            assertEquals(117,db.queryForObject("SELECT quantity FROM warehouse_goods_costs WHERE warehouse_goods_id=?",Integer.class,good));
            exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",caseId,"DS",from,BigDecimal.valueOf(9),"R1","pass","pass0001",null),admin);
            db.update("UPDATE warehouse_goods_location_balances SET pending_putaway_qty=pending_putaway_qty+1 WHERE location_id=? AND warehouse_goods_id=?",from,good);
            db.update("UPDATE warehouse_goods_costs SET quantity=118,total_cost=118 WHERE warehouse_goods_id=?",good);
            db.update("INSERT INTO fulfillment_documents(document_no,document_type,shop_identifier,source_document_id) VALUES('test32','JIT_ORDER','Shop32','order32')");
            long original=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.update("INSERT INTO fulfillment_document_items(document_id,source_line_key,platform_sku,ordered_qty) VALUES(?,'k32','A-TZ-0017',2)",original);
            long originalItem=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.update("INSERT INTO fulfillment_dispatches(dispatch_no,document_id,dispatch_sequence,idempotency_key,warehouse_id,created_by) VALUES('D32',?,1,'dispatch32',1,1)",original);
            long dispatch=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.update("INSERT INTO warehouse_goods_stock_documents(document_type,warehouse_id,warehouse_goods_id,quantity,unit_cost_snapshot,cost_amount_snapshot,operator_id,fulfillment_dispatch_id,fulfillment_document_item_id) VALUES('FULFILLMENT_OUTBOUND',1,?,2,1,2,1,?,?)",good,dispatch,originalItem);
            long out=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            racks.rackPlan(new RackPlan(1,"PT","Q","BIN",12,12,List.of(1),false,false,BigDecimal.TEN),true,admin,request);
            long pt=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='PT-BIN-0012'",Long.class);
            var receive=new com.lue.erp.warehouse.ExceptionController.Action(1,"ORDER",out,"PT",pt,BigDecimal.ONE,"PT1","inspect","inspect01",null);
            long inspected=((Number)exceptions.process(receive,admin).data().get("id")).longValue();
            assertThrows(IllegalArgumentException.class,()->exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"ORDER",out,"PT",pt,BigDecimal.valueOf(2),"PT2","inspect","inspect02",null),admin));
            assertTrue(exceptions.list(1,admin).data().toString().contains("order32 / A-TZ-0017"));
            racks.rackPlan(new RackPlan(1,"TT","Q","BIN",12,12,List.of(1),false,false,BigDecimal.TEN),true,admin,request);
            long tt=db.queryForObject("SELECT id FROM warehouse_locations WHERE location_code='TT-BIN-0012'",Long.class);
            long retired=((Number)exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",inspected,"TT",tt,BigDecimal.ONE,"TT1","retire","retired01",null),admin).data().get("id")).longValue();
            exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",retired,"SCRAP",null,BigDecimal.ONE,"TT2","scrap","scrapped01",null),admin);
            assertEquals(118,db.queryForObject("SELECT quantity FROM warehouse_goods_costs WHERE warehouse_goods_id=?",Integer.class,good));
            var bh=new WarehouseLocationsController.BhPlan(1,"TZ","TZ-A",List.of(
                    new WarehouseLocationsController.Segment(1,25,3),
                    new WarehouseLocationsController.Segment(26,50,2)),BigDecimal.valueOf(6));
            assertEquals(5,((List<?>)racks.bhPlan(bh,false,admin,request).data().get("addresses")).size());
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM bh_slots",Integer.class));
            racks.bhPlan(bh,true,admin,request);
            assertThrows(IllegalArgumentException.class,()->racks.bhPlan(new WarehouseLocationsController.BhPlan(
                1,"TZ","TZ-B",bh.levels(),bh.capacity()),false,admin,request));
            assertEquals(2,((BigDecimal)racks.placement(1,good,BigDecimal.valueOf(20),admin).data().get("remaining")).intValue());
            var next=new HashMap<>(payload);
            next.put("idempotencyKey","bh31");
            var picks=(List<?>)proc.split(next,admin).data().get("items");
            assertEquals(3,picks.size());
            db.update("UPDATE warehouse_goods_location_balances SET pending_putaway_qty=20 WHERE location_id=? AND warehouse_goods_id=?",from,good);
            var overflow=new HashMap<>(payload);
            overflow.put("idempotencyKey","bhExtra");
            overflow.put("overflowAddress","BH-TZ-A-02-01");
            assertThrows(IllegalArgumentException.class,()->proc.split(overflow,admin));
            overflow.put("reason","原层已满");
            var extra=(List<?>)proc.split(overflow,admin).data().get("items");
            assertEquals(4,extra.size());
            var extraLine=(Map<?,?>)extra.get(3);
            assertEquals("原层已满",extraLine.get("reason"));
            proc.closeSplit(((Number)extraLine.get("id")).longValue(),"cancel",Map.of(),admin);
            db.update("UPDATE warehouse_goods_location_balances SET pending_putaway_qty=18 WHERE location_id=? AND warehouse_goods_id=?",from,good);
            for(var pick:picks){
                var item=(Map<?,?>)pick;
                assertTrue(item.get("code").toString().startsWith("BH-TZ-A-01-"));
                proc.closeSplit(((Number)item.get("id")).longValue(),"confirm",Map.of("scan",item.get("code")),admin);
            }
            assertEquals(List.of("BH-TZ-0017","BH-TZ-0017-02","BH-TZ-0017-03"),db.queryForList(
                "SELECT l.scan_code FROM bh_slots z JOIN warehouse_locations l ON l.id=z.location_id WHERE z.level_no=1 ORDER BY slot_no",String.class));
            db.execute("SAVEPOINT beforeReplenish");
            long box36=db.queryForObject("SELECT location_id FROM bh_cards WHERE sequence_no=1",Long.class);
            db.update("UPDATE warehouse_goods_location_balances SET available_qty=38 WHERE location_id=?",ids.get(0));
            db.update("UPDATE warehouse_goods_costs SET quantity=(SELECT SUM(available_qty+locked_qty+pending_putaway_qty+abnormal_qty) FROM warehouse_goods_location_balances WHERE warehouse_id=1 AND warehouse_goods_id=?),total_cost=quantity*average_unit_cost WHERE warehouse_id=1 AND warehouse_goods_id=?",good,good);
            db.update("INSERT INTO fulfillment_dispatch_items(dispatch_id,document_item_id,planned_qty) VALUES(?,?,9)",dispatch,originalItem);
            db.update("INSERT INTO fulfillment_goods_tasks(dispatch_item_id,warehouse_goods_id,units_per_sku,planned_qty) VALUES(LAST_INSERT_ID(),?,1,9)",good);
            long task36=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            var svc36=new com.lue.erp.warehouse.FulfillmentGoodsService(db,new ObjectMapper());
            var bins36=(List<?>)svc36.tasks(dispatch,1).get(0).get("locations");
            assertEquals("RC",((Map<?,?>)bins36.get(0)).get("zoneCode"));
            db.update("UPDATE fulfillment_documents SET document_type='PLATFORM_WAREHOUSE_STOCKING' WHERE id=?",original);
            bins36=(List<?>)svc36.tasks(dispatch,1).get(0).get("locations");
            assertEquals("BH",((Map<?,?>)bins36.get(0)).get("zoneCode"));
            assertThrows(IllegalArgumentException.class,()->exceptions.retire(
                new com.lue.erp.warehouse.ExceptionController.Retirement(good,0,"START","dispatch active"),admin));
            var scope51=new WarehouseGoodsController.GoodsOverview(List.of(good),1L);
            var before51=(BigDecimal)items(controller.overview(scope51,admin).data(),"stock").get(0).get("qty");
            svc36.pick(dispatch,1,Map.of("taskId",task36,"locationId",box36,"quantity",4),1);
            var after51=(BigDecimal)items(controller.overview(scope51,admin).data(),"stock").get(0).get("qty");
            assertEquals(0,before51.subtract(after51).compareTo(BigDecimal.valueOf(4)));
            assertThrows(IllegalArgumentException.class,()->svc36.pick(dispatch,1,Map.of("taskId",task36,"locationId",box36,"quantity",3),1));
            assertTrue(proc.replenishment(1,good,admin).data().toString().contains("heldQty=4"));
            assertTrue(racks.stockSummary(1,good,null,admin).data().toString().contains("lockedQty=4"));
            var move36=new HashMap<String,Object>(Map.of("warehouseId",1,"goodsId",good,"sourceLocationId",box36,
                "targetLocationId",ids.get(0),"purpose","BH_RC","sourceCode","BH-TZ-0017","targetCode","TZ-0017","quantity",3,"idempotencyKey","tooMuch36"));
            assertThrows(IllegalArgumentException.class,()->proc.move(move36,admin));
            move36.put("quantity",2);
            move36.put("idempotencyKey","move36");
            proc.move(move36,admin);
            proc.move(move36,admin);
            assertEquals(40,db.queryForObject("SELECT available_qty FROM warehouse_goods_location_balances WHERE location_id=?",Integer.class,ids.get(0)));
            assertEquals(4,db.queryForObject("SELECT available_qty FROM warehouse_goods_location_balances WHERE location_id=?",Integer.class,box36));
            db.execute("ROLLBACK TO SAVEPOINT beforeReplenish");
            long card=db.queryForObject("SELECT id FROM bh_cards WHERE sequence_no=2",Long.class);
            assertThrows(IllegalArgumentException.class,()->racks.release(card,admin,request));
            db.update("UPDATE warehouse_goods_location_balances SET available_qty=0 WHERE location_id=(SELECT location_id FROM bh_cards WHERE id=?)",card);
            racks.release(card,admin,request);
            assertEquals("BH-TZ-A-01-02",db.queryForObject("SELECT scan_code FROM warehouse_locations WHERE location_name='BH-TZ-A-01-02'",String.class));
            assertTrue(proc.flows(1L,good,admin).data().toString().contains("locationCode=BH-TZ-0017-02"));
            assertTrue(racks.boxes(1,admin).data().toString().contains("BH-TZ-0017-03"));
            db.update("UPDATE warehouse_goods_location_balances SET pending_putaway_qty=6 WHERE location_id=? AND warehouse_goods_id=?",from,good);
            next.put("idempotencyKey","bh32");
            var again=(Map<?,?>)((List<?>)proc.split(next,admin).data().get("items")).get(0);
            assertEquals("BH-TZ-A-01-02",again.get("code"));
            assertEquals("BH-TZ-0017-04",db.queryForObject("SELECT box_code FROM bh_cards WHERE state='RESERVED'",String.class));
            proc.closeSplit(((Number)again.get("id")).longValue(),"cancel",Map.of(),admin);
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM bh_cards WHERE state='RESERVED'",Integer.class));
            com.lue.erp.warehouse.BinCapacity.requireRoom(db,1,ids.get(2),BigDecimal.ONE);
            assertThrows(IllegalArgumentException.class,()->com.lue.erp.warehouse.BinCapacity.requireRoom(db,1,ids.get(0),BigDecimal.valueOf(13)));
            assertThrows(IllegalArgumentException.class,()->racks.capacity(new WarehouseLocationsController.CapacityBatch(1,ids,BigDecimal.TEN,false),admin,request));
            db.update("INSERT INTO suppliers(supplier_code,supplier_name) VALUES('S33','supplier33')");
            long supplier=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.execute("SAVEPOINT directBH");
            long empty=db.queryForObject("SELECT location_id FROM bh_slots WHERE address='BH-TZ-A-01-02'",Long.class);
            db.update("UPDATE warehouse_locations SET capacity_qty=20 WHERE id=?",empty);
            db.update("UPDATE warehouse_goods_location_balances SET available_qty=0 WHERE location_id=?",ids.get(0));
            db.update("UPDATE warehouse_locations SET capacity_qty=10 WHERE id=?",ids.get(0));
            db.update("UPDATE warehouse_goods_costs SET quantity=(SELECT SUM(available_qty+locked_qty+pending_putaway_qty+abnormal_qty) FROM warehouse_goods_location_balances WHERE warehouse_id=1 AND warehouse_goods_id=?),total_cost=quantity*average_unit_cost WHERE warehouse_id=1 AND warehouse_goods_id=?",good,good);
            long poBH=((Number)proc.create(Map.of("supplierId",supplier,"warehouseId",1,"idempotencyKey","createBH","freight",4,"extra",1,"basis","QUANTITY",
                    "items",List.of(Map.of("goodsId",good,"quantity",23,"suggestedPrice",2))),admin).data().get("id")).longValue();
            long itemBH=db.queryForObject("SELECT id FROM purchase_order_items WHERE purchase_order_id=?",Long.class,poBH);
            proc.confirm(poBH,Map.of("idempotencyKey","confirmBH46","items",List.of(Map.of("itemId",itemBH,"confirmedQty",23))),admin);
            assertEquals("PARTIALLY_RECEIVED",proc.receive(poBH,Map.of("warehouseId",1,"itemId",itemBH,"quantity",10,
                "locationId",ids.get(0),"actualUnitPrice",2,"idempotencyKey","firstBH"),admin).data().get("status"));
            assertTrue(proc.receiptLocations(1,admin).data().toString().contains("BH-TZ-A-01-02"));
            Map<String,Object> restBH=Map.of("warehouseId",1,"itemId",itemBH,"quantity",13,
                "locationId",empty,"actualUnitPrice",2,"idempotencyKey","restBH");
            proc.receive(poBH,restBH,admin);
            proc.receive(poBH,restBH,admin);
            assertEquals(23,db.queryForObject("SELECT received_qty FROM purchase_order_items WHERE id=?",Integer.class,itemBH));
            var chargedLine=items(proc.purchase(poBH,admin).data(),"items").get(0);
            var charge=(Map<?,?>)chargedLine.get("charge");
            assertEquals(0,new BigDecimal("5").compareTo((BigDecimal)charge.get("applied")));
            assertEquals(0,new BigDecimal("51").compareTo((BigDecimal)charge.get("landed")));
            assertEquals(0,new BigDecimal("51").compareTo(db.queryForObject("SELECT SUM(l.amount) FROM warehouse_goods_cost_layers l JOIN purchase_receipts r ON r.id=l.purchase_receipt_id WHERE r.purchase_order_id=?",BigDecimal.class,poBH)));
            assertEquals(13,db.queryForObject("SELECT available_qty FROM warehouse_goods_location_balances WHERE location_id=?",Integer.class,empty));
            assertEquals("BH-TZ-0017-04",db.queryForObject("SELECT scan_code FROM warehouse_locations WHERE id=?",String.class,empty));
            var start37=new com.lue.erp.warehouse.ExceptionController.Retirement(good,0,"START","end of line");
            assertThrows(AccessDeniedException.class,()->exceptions.retire(start37,denied));
            exceptions.retire(start37,admin);
            assertThrows(IllegalArgumentException.class,()->exceptions.retire(start37,admin));
            assertTrue(racks.stockSummary(1,good,null,admin).data().toString().contains("availableQty=0"));
            long id37=db.queryForObject("SELECT id FROM goods_retirements WHERE live_goods=?",Long.class,good);
            assertTrue(exceptions.list(1,admin).data().toString().contains("status=MOVING"));
            var clear37=new com.lue.erp.warehouse.ExceptionController.Retirement(good,id37,"CLEAR","checked");
            assertThrows(IllegalArgumentException.class,()->exceptions.retire(clear37,admin));
            assertThrows(IllegalArgumentException.class,()->proc.move(Map.of("warehouseId",1,"goodsId",good,"sourceLocationId",empty,
                "targetLocationId",ids.get(0),"quantity",1,"idempotencyKey","stop37"),admin));
            assertTrue(((List<?>)proc.replenishment(1,good,admin).data().get("items")).isEmpty());
            exceptions.retire(new com.lue.erp.warehouse.ExceptionController.Retirement(good,id37,"CANCEL","restore"),admin);
            exceptions.retire(start37,admin);
            assertThrows(IllegalArgumentException.class,()->exceptions.retire(clear37,admin));
            db.update("UPDATE warehouse_goods_location_balances SET available_qty=0,pending_putaway_qty=0 WHERE warehouse_goods_id=?",good);
            exceptions.retire(new com.lue.erp.warehouse.ExceptionController.Retirement(good,
                db.queryForObject("SELECT id FROM goods_retirements WHERE live_goods=?",Long.class,good),"CLEAR","checked"),admin);
            assertTrue(exceptions.list(1,admin).data().toString().contains("status=CLEARED"));
            db.execute("ROLLBACK TO SAVEPOINT directBH");
            long article=goods("receipt quality");
            long po=((Number)proc.create(Map.of("supplierId",supplier,"warehouseId",1,"idempotencyKey","create33",
                    "items",List.of(Map.of("goodsId",article,"quantity",100,"suggestedPrice",2))),admin).data().get("id")).longValue();
            long item=db.queryForObject("SELECT id FROM purchase_order_items WHERE purchase_order_id=?",Long.class,po);
            db.update("UPDATE purchase_orders SET status='CONFIRMED' WHERE id=?",po);
            db.update("UPDATE purchase_order_items SET confirmed_qty=100 WHERE id=?",item);
            Map<String,Object> onlyWrong=Map.of("warehouseId",1,"itemId",item,"quantity",1,"wrong",1,
                    "tgId",tg,"qualityReason","wrong model","actualUnitPrice",2,"idempotencyKey","wrong33");
            assertEquals("CONFIRMED",proc.receive(po,onlyWrong,admin).data().get("status"));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM purchase_receipts WHERE purchase_order_id=?",Integer.class,po));
            long firstWrong=db.queryForObject("SELECT id FROM wrong_deliveries WHERE order_item_id=?",Long.class,item);
            proc.returnWrong(firstWrong,Map.of("tracking","SF32"),admin);
            var splitLine=Map.of("itemId",item,"locationId",from,"quantity",100,"actualUnitPrice",2,"defects",8,"wrong",2,"ccId",cc,"tgId",tg,"qualityReason","wrong color");
            Map<String,Object> inbound=Map.of("warehouseId",1,"items",List.of(splitLine),"idempotencyKey","receive33");
            assertTrue(proc.qualityBins(1,admin).data().toString().contains("CC-BIN-0012"));
            assertEquals("PARTIALLY_RECEIVED",proc.receive(po,inbound,admin).data().get("status"));
            proc.receive(po,inbound,admin);
            assertEquals(98,db.queryForObject("SELECT received_qty FROM purchase_order_items WHERE id=?",Integer.class,item));
            assertEquals(196,db.queryForObject("SELECT total_cost FROM warehouse_goods_costs WHERE warehouse_goods_id=?",Integer.class,article));
            assertEquals(8,db.queryForObject("SELECT abnormal_qty FROM warehouse_goods_location_balances WHERE warehouse_goods_id=? AND location_id=?",Integer.class,article,cc));
            assertEquals(90,db.queryForObject("SELECT pending_putaway_qty FROM warehouse_goods_location_balances WHERE warehouse_goods_id=? AND location_id=?",Integer.class,article,from));
            long custody=db.queryForObject("SELECT id FROM wrong_deliveries WHERE order_item_id=? AND tracking_no IS NULL",Long.class,item);
            assertFalse(proc.qualityBins(1,admin).data().toString().contains("TG-BIN-0012"));
            proc.returnWrong(custody,Map.of("tracking","SF33"),admin);
            proc.returnWrong(custody,Map.of("tracking","SF33"),admin);
            assertTrue(exceptions.list(1,admin).data().toString().contains("SF33"));
            Map<String,Object> refill=Map.of("itemId",item,"quantity",2,"locationId",from,"wrongDeliveryId",custody,"replacementTracking","NEW33","actualUnitPrice",2);
            var completed=proc.receive(po,Map.of("warehouseId",1,"idempotencyKey","replacement34","items",List.of(refill)),admin);
            assertEquals("RECEIVED",completed.data().get("status"));
            assertTrue(exceptions.list(1,admin).data().toString().contains("NEW33"));
            long defect=db.queryForObject("SELECT document_id FROM exception_actions WHERE receipt_link IS NOT NULL AND destination='CC' ORDER BY document_id DESC LIMIT 1",Long.class);
            long staged=((Number)exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",defect,"TG",tg,BigDecimal.valueOf(4),"TG34","return","stage034",null),admin).data().get("id")).longValue();
            assertThrows(IllegalArgumentException.class,()->exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",staged,"SEND",null,BigDecimal.valueOf(4),"TG34","return","invalid34",null),admin));
            long shipped=((Number)exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"CASE",staged,"SEND",null,BigDecimal.valueOf(4),"TG34","return","return034",null,"OUT34",true),admin).data().get("id")).longValue();
            var pass=new com.lue.erp.warehouse.ExceptionController.Action(1,"SWAP",shipped,"DS",from,BigDecimal.ONE,"IN34","pass","pass0034",null,"SF34",false);
            exceptions.process(pass,admin);
            exceptions.process(pass,admin);
            assertTrue(exceptions.list(1,admin).data().toString().contains("OUT34"));
            assertThrows(IllegalArgumentException.class,()->exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"SWAP",shipped,"CC",cc,BigDecimal.valueOf(4),"IN34","bad","extra034",null,"SF34",false),admin));
            exceptions.process(new com.lue.erp.warehouse.ExceptionController.Action(1,"SWAP",shipped,"CC",cc,BigDecimal.valueOf(3),"IN34","bad","returncc34",null,"SF34",false),admin);
            assertEquals(100,db.queryForObject("SELECT received_qty FROM purchase_order_items WHERE id=?",Integer.class,item));
            assertEquals(200,db.queryForObject("SELECT total_cost FROM warehouse_goods_costs WHERE warehouse_goods_id=?",Integer.class,article));
            assertTrue(proc.qualityBins(1,admin).data().toString().contains("TG-BIN-0012"));
        });
    }

    @Test void previewDoesNotAllocate() {
        long a=goods("old1"),b=goods("old2");
        long cat=db.queryForObject("SELECT id FROM goods_categories WHERE code='TZ'",Long.class);
        var ids=List.of(b,a);
        assertThrows(AccessDeniedException.class,()->controller.codePreview(cat,ids,denied));
        var result=controller.codePreview(cat,ids,admin).data();
        assertEquals(result,controller.codePreview(cat,ids,admin).data());
        assertTrue(result.toString().contains("TZ-0002"));
        assertEquals(1L,db.queryForObject("SELECT next_number FROM goods_categories WHERE id=?",Long.class,cat));
    }

    @AfterAll void close() {
        try {if(legacySnapshot!=null)assertEquals(legacySnapshot,snapshot(),"Goods/composition APIs must not write V1 inventory, purchasing, fulfillment or profit");}
        finally {if(context!=null)context.close();}
    }

    @Test void categoryNumbersAreAtomicAndRetriesReturnTheSameGoods() throws Exception {
        var category=Map.<String,Object>of("name","Test series","code","qz");
        assertThrows(AccessDeniedException.class,()->controller.category(category,denied,request));
        long id=((Number)controller.category(category,admin,request).data().get("id")).longValue();
        var body=Map.<String,Object>of("categoryId",id,"requestKey",UUID.randomUUID().toString(),"goodsName","test","unit","roll");
        var pool=Executors.newFixedThreadPool(3);
        try {
            Callable<Map<String,Object>> issue=()->controller.createGoods(body,admin,request).data();
            var other=new HashMap<>(body);
            other.put("requestKey",UUID.randomUUID().toString());
            var calls=pool.invokeAll(List.of(issue,issue,()->controller.createGoods(other,admin,request).data()));
            assertEquals(calls.get(0).get().get("id"),calls.get(1).get().get("id"));
            assertEquals(Set.of("QZ-0001","QZ-0002"),Set.of(calls.get(0).get().get("goodsCode"),calls.get(2).get().get("goodsCode")));
            long goods=((Number)calls.get(0).get().get("id")).longValue();
            assertThrows(IllegalArgumentException.class,()->controller.updateGoods(goods,goodsBody("renamed"),admin,request));
            other.put("requestKey",UUID.randomUUID().toString());
            other.put("unit","");
            assertThrows(IllegalArgumentException.class,()->controller.createGoods(other,admin,request));
            assertEquals(3L,db.queryForObject("SELECT next_number FROM goods_categories WHERE id=?",Long.class,id));
            other.put("unit","roll");
            db.update("UPDATE goods_categories SET next_number=10000 WHERE id=?",id);
            assertEquals("QZ-10000",controller.createGoods(other,admin,request).data().get("goodsCode"));
        } finally { pool.shutdownNow(); }
    }

    @Test void platformCodesStayReservedAcrossShopsAndIgnoreCaseAndWhitespace(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM platform_sku_registry WHERE normalized='OLDCODE'",Integer.class));
        assertThrows(IllegalArgumentException.class,()->tx.executeWithoutResult(status->
            com.lue.erp.mapping.PlatformSkuRegistry.reserve(db,2L,"OLD CODE")));
        tx.executeWithoutResult(status->com.lue.erp.mapping.PlatformSkuRegistry.reserve(db,1L,"A-TZ-0001-1Roll"));
        assertThrows(IllegalArgumentException.class,()->tx.executeWithoutResult(status->
            com.lue.erp.mapping.PlatformSkuRegistry.reserve(db,2L," a-tz-0001-1 ROLL ")));
        tx.executeWithoutResult(status->com.lue.erp.mapping.PlatformSkuRegistry.reserve(db,2L,"B-TZ-0001-1Roll"));
    }

    @Test void releaseCheckIsPerShopAndRejectsOutdatedEvidence(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            long g=goods("Review"),s=sku();
            version(s,List.of(line(g,"1",null)),"review version");
            db.update("INSERT INTO goods_retirements(goods_id,reason,started_by) VALUES(?,'test',1)",g);
            long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.update("INSERT INTO shop_sku_mappings(shop_id,sku_id,platform_sku,status) VALUES(1,?,'A-review38','INACTIVE'),(2,?,'B-review38','ACTIVE')",s,s);
            long a=db.queryForObject("SELECT id FROM shop_sku_mappings WHERE platform_sku='A-review38'",Long.class);
            long b=db.queryForObject("SELECT id FROM shop_sku_mappings WHERE platform_sku='B-review38'",Long.class);
            var review=new com.lue.erp.warehouse.RetirementReview(db,context.getBean(AuthService.class));
            assertThrows(AccessDeniedException.class,()->review.inspect(id,denied));
            var data=review.inspect(id,admin).data();
            assertEquals(2,items(data,"shops").size());
            assertTrue(data.get("blocks").toString().contains("SKU 组成"));
            var proof=new com.lue.erp.warehouse.RetirementReview.Proof(a,0,0,true,"confirmed");
            assertThrows(IllegalArgumentException.class,()->review.record(id,new com.lue.erp.warehouse.RetirementReview.Proof(b,0,0,true,"active"),admin));
            review.record(id,proof,admin);
            assertThrows(IllegalArgumentException.class,()->review.record(id,proof,admin));
            assertEquals(1,items(review.inspect(id,admin).data(),"history").size());
            db.update("UPDATE shop_sku_mappings SET review_version=review_version+1 WHERE id=?",a);
            for(var row:items(review.inspect(id,admin).data(),"shops"))assertEquals(0,((Number)row.get("checked")).intValue());
        });
    }

    @Test void failedSelectionReviewRollsBackNumberAndSku(){
        var review=context.getBean(SelectionReviewController.class);
        long cat=db.queryForObject("SELECT id FROM goods_categories WHERE code='TZ'",Long.class);
        long next=db.queryForObject("SELECT next_number FROM goods_categories WHERE id=?",Long.class,cat);
        var before=db.queryForList("SELECT id FROM skus ORDER BY id");
        db.update("""
            INSERT INTO selection_candidates(source_url,source_key,title,category_id,purchase_price,status,owner_id,updated_by)
            VALUES ('https://example.org/rollback','rollback41','test',?,1,'READY',1,1)
            """,cat);
        long id=db.queryForObject("SELECT id FROM selection_candidates WHERE source_key='rollback41'",Long.class);
        try{
            db.update("INSERT INTO selection_specs(candidate_id,position_no,suffix,units) VALUES (?,0,'1Roll',1)",id);
            db.update("INSERT INTO selection_shops VALUES (?,1),(?,2)",id,id);
            var bad=new SelectionReviewController.Review(0,"APPROVE","",1L,"卷","JIT",
                    List.of(new SalesSpecController.Shop(1,"A"),new SalesSpecController.Shop(2,"A")));
            assertThrows(IllegalArgumentException.class,()->review.review(id,bad,admin,request));
            assertEquals(next,db.queryForObject("SELECT next_number FROM goods_categories WHERE id=?",Long.class,cat));
            assertEquals(before,db.queryForList("SELECT id FROM skus ORDER BY id"));
            assertEquals("READY",db.queryForObject("SELECT status FROM selection_candidates WHERE id=?",String.class,id));
        }finally{
            db.update("DELETE FROM selection_specs WHERE candidate_id=?",id);
            db.update("DELETE FROM selection_shops WHERE candidate_id=?",id);
            db.update("DELETE FROM selection_candidates WHERE id=?",id);
        }
    }

    @Test void mobileDraftAndDuplicate(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            var desk=new SelectionController(db,context.getBean(AuthService.class));
            var input=new SelectionController.MobileEntry("https://example.com/mobile51",
                new SelectionController.Draft(0,"测试","",null,"",null,"","SAVE",List.of(),null,null));
            assertTrue(desk.mobileOptions(admin).data().containsKey("categories"));
            assertNotNull(desk.mobile(input,admin).data().get("code"));
            assertThrows(IllegalArgumentException.class,()->desk.mobile(input,admin));
            assertThrows(AccessDeniedException.class,()->desk.mobile(input,denied));
        });
    }

    private org.springframework.mock.web.MockMultipartFile orders52(String platform,String second){
        try(var workbook=new org.apache.poi.xssf.usermodel.XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()){
            var sheet=workbook.createSheet("订单");
            var header=sheet.createRow(0);
            var names=List.of("店铺标识","平台订单号","平台 SKU","订单模式","数量","销售收入（元）","订单日期");
            for(int i=0;i<names.size();i++)header.createCell(i).setCellValue(names.get(i));
            for(int i=1;i<=2;i++){
                var row=sheet.createRow(i);
                var cells=List.of("A","v52-test-"+i,platform,i==1?"JIT":second,"1","50","2026-12-21");
                for(int j=0;j<cells.size();j++)row.createCell(j).setCellValue(cells.get(j));
            }
            workbook.write(out);
            return new org.springframework.mock.web.MockMultipartFile("file","modes.xlsx","application/octet-stream",out.toByteArray());
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private SelectionFlowController.Plan plan52(){
        var pricing=new PricingController(db,context.getBean(AuthService.class),controller);
        long rid=pricing.rule(new PricingController.Rule("F"+UUID.randomUUID(),BigDecimal.ONE,BigDecimal.valueOf(70),BigDecimal.ZERO,"CENT",null),admin).data();
        return new SelectionFlowController.Plan(rid,BigDecimal.ZERO,List.of());
    }
    private void processed(long id,long revision){
        var flow=new SelectionFlowController(db,context.getBean(AuthService.class));
        assertTrue(flow.images(0,admin).data().toString().contains("PENDING"));
        var first=new SelectionFlowController.Progress(revision,"COLLECTED","test");
        var last=new SelectionFlowController.Progress(revision,"PROCESSED","test-final");
        assertThrows(AccessDeniedException.class,()->flow.progress(id,first,denied));
        assertThrows(IllegalArgumentException.class,()->flow.progress(id,last,admin));
        assertThrows(IllegalArgumentException.class,()->flow.progress(id,new SelectionFlowController.Progress(revision-1,"COLLECTED","test"),admin));
        flow.progress(id,first,admin);
        flow.progress(id,first,admin);
        flow.progress(id,last,admin);
        flow.progress(id,last,admin);
    }
    @Test void selectionDefaultAndSupplyBeforeChoosingShops(){
        new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class)).executeWithoutResult(status->{
            status.setRollbackOnly();
            var flow=new SelectionFlowController(db,context.getBean(AuthService.class));
            flow.setDefault(new SelectionFlowController.DefaultRule(-1L),admin);
            var plan=new SelectionFlowController.Plan(SelectionFlowController.defaultRule(db),BigDecimal.ZERO,List.of());
            var spec=new SelectionController.Spec("A",BigDecimal.ONE);
            var estimate=SelectionFlowController.compute(db,new SelectionFlowController.Estimate(new BigDecimal("2.25"),List.of(),List.of(spec),plan));
            assertTrue(estimate.lines().isEmpty());
            assertEquals(new BigDecimal("6.08"),estimate.supply().get(0).price());
            var id=plan52().ruleId();
            flow.setDefault(new SelectionFlowController.DefaultRule(id),admin);
            assertEquals(id,SelectionFlowController.defaultRule(db));
            var pair=List.of(spec,new SelectionController.Spec("B",BigDecimal.valueOf(2)));
            var profits=java.util.Map.of("A",BigDecimal.ZERO,"B",new BigDecimal("3.25"));
            for(var factor:List.of(BigDecimal.ONE,new BigDecimal("0.7"))){
                var custom=new SelectionFlowController.Plan(id,BigDecimal.ZERO,List.of(),profits,factor);
                var result=SelectionFlowController.compute(db,new SelectionFlowController.Estimate(new BigDecimal("2.25"),List.of(),pair,custom));
                assertEquals(factor.equals(BigDecimal.ONE)?List.of(new BigDecimal("2.25"),new BigDecimal("7.75")):
                    List.of(new BigDecimal("3.22"),new BigDecimal("11.08")),result.supply().stream().map(SelectionFlowController.Supply::price).toList());
            }
            assertThrows(IllegalArgumentException.class,()->SelectionFlowController.validatePricing(pair,profits,BigDecimal.ZERO));
            assertThrows(IllegalArgumentException.class,()->SelectionFlowController.validatePricing(pair,java.util.Map.of("A",BigDecimal.ONE),BigDecimal.ONE));
            var manual=new SelectionFlowController.Plan(id,BigDecimal.ZERO,List.of(new SelectionFlowController.Change(0,"A",BigDecimal.TEN)));
            var quote=SelectionFlowController.compute(db,new SelectionFlowController.Estimate(BigDecimal.ONE,List.of(1L,2L),List.of(spec),manual));
            assertEquals(List.of(BigDecimal.TEN,BigDecimal.TEN),quote.lines().stream().map(SelectionFlowController.Line::price).toList());
        });
    }
    @Test void selectionReviewCreatesOneSharedGoodsRecord(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            var desk=new SelectionController(db,context.getBean(AuthService.class));
            var review=context.getBean(SelectionReviewController.class);
            var cat=controller.category(Map.of("code","XPQ","name","Review"),admin,request).data().get("id");
            var category=((Number)cat).longValue();
            context.getBean(WarehouseLocationsController.class).rackPlan(
                new RackPlan(1,"RC","XPQ-A","XPQ",1,1,List.of(1),false,false),true,admin,request);
            db.update("INSERT INTO image_assets(source_type,object_key,created_by) VALUES('UPLOAD','test41',1)");
            long asset=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            var specs=List.of(new SelectionController.Spec("1Roll",BigDecimal.ONE,BigDecimal.TEN,null,null,new BigDecimal("0.048")),new SelectionController.Spec("2Rolls",BigDecimal.valueOf(2),BigDecimal.valueOf(20),null,null,new BigDecimal("0.048")));
            for(int n=1;n<=2;n++){
                String url="https://detail.1688.com/offer/777777"+n+".html";
                desk.add(new SelectionController.Batch(List.of(url)),admin);
                long id=db.queryForObject("SELECT id FROM selection_candidates WHERE source_url=?",Long.class,url);
                for(int rev:List.of(0,2)){
                    desk.save(id,new SelectionController.Draft(rev,"贴纸","Stickers",category,"500 贴",new BigDecimal("2.25"),"","SUBMIT",
                        specs,List.of(1L,2L),List.of(new SelectionController.Photo(asset,"REFERENCE"),new SelectionController.Photo(asset,"FINAL")),null,new SelectionFlowController.Plan(plan52().ruleId(),BigDecimal.ZERO,List.of(new SelectionFlowController.Change(1L,"2Rolls",new BigDecimal("11.99"))))),admin);
                    if(rev==0)review.review(id,new SelectionReviewController.Review(1,"RETURN","改标题",null,null,null,null),admin,request);
                }
                var input=new SelectionReviewController.Review(3,"APPROVE","",1L,"卷","JIT",
                    List.of(new SalesSpecController.Shop(1,"A"),new SalesSpecController.Shop(2,"B")));
                assertThrows(AccessDeniedException.class,()->review.review(id,input,denied,request));
                assertThrows(IllegalArgumentException.class,()->SelectionFlowController.requireProcessed(db,id));
                processed(id,3);
                var result=review.review(id,input,admin,request).data();
                if(n==1){
                    var orders=new com.lue.erp.orders.OrderController(db,context.getBean(AuthService.class),new ObjectMapper().findAndRegisterModules(),
                        org.mockito.Mockito.mock(com.lue.erp.profits.ProfitCalculationService.class));
                    String platform=db.queryForObject("SELECT platform_sku FROM selection_listing_prices WHERE candidate_id=? AND shop_id=1 ORDER BY sku_id LIMIT 1",String.class,id);
                    assertThrows(IllegalArgumentException.class,()->orders.upload(orders52(platform,""),admin,request));
                    orders.upload(orders52(platform,"WAREHOUSE"),admin,request);
                    assertEquals(2,db.queryForObject("SELECT COUNT(DISTINCT order_mode) FROM order_summaries WHERE platform_sku=? AND sku_id IS NOT NULL",Integer.class,platform));
                }
                var flow=new SelectionFlowController(db,context.getBean(AuthService.class));
                assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM shop_sku_mappings WHERE platform_sku LIKE '%XPQ-%' AND default_order_mode IS NOT NULL",Integer.class));
                assertEquals(0,new BigDecimal("11.99").compareTo(db.queryForObject("SELECT price FROM selection_listing_prices WHERE candidate_id=? AND shop_id=1 AND platform_sku LIKE '%2Rolls'",BigDecimal.class,id)));
                assertEquals(0,new BigDecimal("7.86").compareTo(db.queryForObject("SELECT price FROM selection_listing_prices WHERE candidate_id=? AND shop_id=2 AND platform_sku LIKE '%2Rolls'",BigDecimal.class,id)));
                var task=db.queryForObject("SELECT id FROM selection_draft_tasks WHERE candidate_id=? AND shop_id=1",Long.class,id);
                assertTrue(flow.drafts(0,admin).data().toString().contains("11.99"));
                assertTrue(flow.drafts(0,admin).data().toString().contains("weightKg=0.048"));
                var claim=new SelectionFlowController.Claim(4,"test_worker_52");
                assertEquals("CLAIMED",flow.claim(task,claim,admin).data());
                assertEquals("RESUME",flow.claim(task,claim,admin).data());
                assertThrows(IllegalArgumentException.class,()->flow.claim(task,new SelectionFlowController.Claim(4,"test_worker_53"),admin));
                assertThrows(IllegalArgumentException.class,()->flow.receipt(task,new SelectionFlowController.Receipt(4,"test-"+id,"unrelated_key"),admin));
                var receipt=new SelectionFlowController.Receipt(4,"test-"+id,claim.claimKey());
                flow.receipt(task,receipt,admin);
                flow.receipt(task,receipt,admin);
                assertThrows(IllegalArgumentException.class,()->flow.receipt(task,new SelectionFlowController.Receipt(4,"other",claim.claimKey()),admin));
                assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM selection_draft_tasks WHERE candidate_id=? AND draft_id IS NULL",Integer.class,id));
                assertEquals("XPQ-000"+n,result.get("goodsCode"));
                assertEquals(n==1,result.get("assigned"));
                if(n==1){
                    String other="https://detail.1688.com/offer/880042.html";
                    desk.add(new SelectionController.Batch(List.of(other)),admin);
                    long second=db.queryForObject("SELECT id FROM selection_candidates WHERE source_url=?",Long.class,other);
                    desk.save(second,new SelectionController.Draft(0,"同款","Same",category,"500 贴",new BigDecimal("1.75"),"","SUBMIT",
                            specs,List.of(1L),List.of(),null,plan52()),admin);
                    processed(second,1);
                    var match=review.matches(second,"XPQ-0001",admin).data().get(0);
                    assertEquals(result.get("goodsId"),match.get("id"));
                    long good=((Number)match.get("id")).longValue();
                    var source=new SelectionReviewController.Source(1,good,"XPQ-0001","卷","同款");
                    assertThrows(AccessDeniedException.class,()->review.source(second,source,denied));
                    assertThrows(IllegalArgumentException.class,()->review.source(second,
                            new SelectionReviewController.Source(1,good,"XPQ-0001","包",""),admin));
                    review.source(second,source,admin);
                    assertThrows(IllegalArgumentException.class,()->review.source(second,source,admin));
                    assertEquals(2,items(desk.details(id,admin).data(),"sources").size());
                    var proc=new com.lue.erp.warehouse.GoodsProcurementController(db,context.getBean(AuthService.class),new ObjectMapper());
                    assertThrows(AccessDeniedException.class,()->proc.sources(good,denied));
                    db.update("UPDATE selection_candidates SET packing=JSON_OBJECT('unit','卷','pieces',500,'pieceUnit','贴') WHERE id=?",second);
                    var options=items(proc.sources(good,admin).data(),"sources");
                    assertEquals(2,options.size());
                    assertTrue(options.stream().anyMatch(x->new BigDecimal("0.350000").equals(x.get("perHundred"))));
                    db.update("INSERT INTO suppliers(supplier_code,supplier_name) VALUES('S44','supplier44')");
                    long supplier=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                    var line=Map.of("goodsId",good,"quantity",3,"suggestedPrice","1.60","sourceId",second,"sourceQuote","1.75","sourceUnit","卷");
                    var order=Map.<String,Object>of("supplierId",supplier,"warehouseId",1,"idempotencyKey","order44","items",List.of(line));
                    long po=((Number)proc.create(order,admin).data().get("id")).longValue();
                    assertEquals(po,proc.create(order,admin).data().get("id") instanceof Number num?num.longValue():-1L);
                    var savedLine=items(proc.purchase(po,admin).data(),"items").get(0);
                    assertEquals(new BigDecimal("4.8000"),savedLine.get("totalAmount"));
                    assertEquals(new BigDecimal("1.7500"),((Map<?,?>)savedLine.get("source")).get("quote"));
                    var bind=new com.lue.erp.warehouse.GoodsProcurementController.Binding(0L,supplier);
                    assertThrows(AccessDeniedException.class,()->proc.bindSupplier(good,second,bind,denied));
                    assertEquals(1L,proc.bindSupplier(good,second,bind,admin).data());
                    assertThrows(IllegalArgumentException.class,()->proc.bindSupplier(good,second,bind,admin));
                    assertTrue(items(desk.details(id,admin).data(),"sources").stream().anyMatch(x->"supplier44".equals(x.get("supplierName"))));
                    var bound=new HashMap<String,Object>(line);
                    bound.put("bindingRevision",1);
                    db.update("INSERT INTO suppliers(supplier_code,supplier_name) VALUES('S45','supplier45')");
                    long otherSupplier=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                    assertThrows(IllegalArgumentException.class,()->proc.create(Map.of("supplierId",otherSupplier,"warehouseId",1,
                            "idempotencyKey","mismatch45","items",List.of(bound)),admin));
                    var boundOrder=proc.create(Map.of("supplierId",supplier,"warehouseId",1,"idempotencyKey","match45","items",List.of(bound)),admin);
                    long boundPo=((Number)boundOrder.data().get("id")).longValue();
                    assertEquals(2L,proc.bindSupplier(good,second,new com.lue.erp.warehouse.GoodsProcurementController.Binding(1L,otherSupplier),admin).data());
                    assertEquals("supplier44",proc.purchase(boundPo,admin).data().get("supplierName"));
                    assertEquals(3L,proc.bindSupplier(good,second,new com.lue.erp.warehouse.GoodsProcurementController.Binding(2L,null),admin).data());
                    assertThrows(IllegalArgumentException.class,()->proc.create(Map.of("supplierId",supplier,"warehouseId",1,
                            "idempotencyKey","stale45","items",List.of(bound)),admin));
                    assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM source_supplier_history WHERE candidate_id=?",Integer.class,second));
                    var invalid=new HashMap<String,Object>(line);
                    invalid.put("sourceId",id);
                    assertThrows(IllegalArgumentException.class,()->proc.create(Map.of("supplierId",supplier,"warehouseId",1,
                            "idempotencyKey","bad44","items",List.of(invalid)),admin));
                    assertEquals(0,new BigDecimal("2.25").compareTo(db.queryForObject(
                            "SELECT reference_purchase_price FROM warehouse_goods WHERE id=?",BigDecimal.class,good)));
                }
                assertThrows(IllegalArgumentException.class,()->review.review(id,input,admin,request));
                assertEquals(2,items(desk.details(id,admin).data(),"reviews").size());
                long reviewed=((Number)result.get("goodsId")).longValue();
                var overview=controller.overview(new WarehouseGoodsController.GoodsOverview(List.of(reviewed),1L),admin).data();
                var linked=items(overview,"children");
                assertEquals(2,linked.size());
                for(int k=0;k<2;k++){
                    var child=linked.get(k);
                    var detail=controller.productDetails(((Number)child.get("id")).longValue(),admin).data();
                    assertEquals(0,new BigDecimal("0.048").compareTo((BigDecimal)detail.get("weightKg")));
                    assertEquals(0,new BigDecimal(k==0?"4.65":"7.86").compareTo((BigDecimal)detail.get("supplyPrice")));
                    assertEquals((k+1)*10,((Number)detail.get("length")).intValue());
                    assertEquals(2,items(child,"shops").size());
                    assertEquals(detail.get("compositionPrice"),child.get("compositionPrice"));
                    assertNotNull(child.get("goodsCodes"));
                    assertEquals(0,new BigDecimal("2.25").multiply(BigDecimal.valueOf(k+1))
                        .compareTo((BigDecimal)child.get("compositionPrice")));
                }
                assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM shop_sku_mappings WHERE platform_sku LIKE ?",Integer.class,"%-XPQ-000"+n+"-%"));
                assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM image_asset_links WHERE object_type='WAREHOUSE_GOODS' AND object_id=? AND is_primary=TRUE",Integer.class,result.get("goodsId")));
                assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM warehouse_goods_location_balances WHERE warehouse_goods_id=?",Integer.class,result.get("goodsId")));
            }
            assertEquals(1L,desk.list("XPQ","PENDING_BIN","desc",1,admin).data().get("total"));
        });
    }

    @Test void sharedPackPlanAndWarehouseCostPreview(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            long sku=sku(),good=goods("pack47");
            db.update("UPDATE warehouse_goods SET reference_purchase_price=2.25 WHERE id=?",good);
            controller.createVersion(sku,Map.of("changeReason","packing47","items",List.of(
                    new HashMap<>(Map.of("warehouseGoodsId",good,"quantity",2)))),admin,request);
            db.update("""
                INSERT INTO package_materials(material_code,material_name,category,unit,unit_price) VALUES
                ('B47','Bag','PRODUCT_PACKAGING','pcs',0.1),('L47','Label','SHIPPING_MATERIAL','pcs',0.05)
                """);
            db.update("""
                UPDATE skus SET default_product_packaging_plan=JSON_ARRAY(JSON_OBJECT('materialCode','B47','quantity',1)),
                   default_shipping_material_plan=JSON_ARRAY(JSON_OBJECT('materialCode','L47','quantity',2)) WHERE id=?
                """,sku);
            assertThrows(AccessDeniedException.class,()->controller.costPreview(sku,1L,denied));
            var quote=controller.costPreview(sku,1L,admin).data();
            assertEquals(3,items(quote,"items").size());
            assertEquals(new BigDecimal("4.7000"),quote.get("total"));
            var pricing=new PricingController(db,context.getBean(AuthService.class),controller);
            var rule=new PricingController.Rule("试算",BigDecimal.valueOf(2),BigDecimal.valueOf(70),new BigDecimal("0.3"),"CENT",null);
            assertThrows(AccessDeniedException.class,()->pricing.rule(rule,denied));
            long rid=pricing.rule(rule,admin).data();
            var input=new PricingController.Quote(rid,1L,null,"",new BigDecimal("0.2"),BigDecimal.TEN,BigDecimal.valueOf(8),"测试",new BigDecimal("4.5"),true,BigDecimal.valueOf(2),BigDecimal.valueOf(70));
            var result=pricing.quote("SKU",sku,input,admin).data();
            assertEquals(new BigDecimal("10.00"),result.get("suggested"));
            assertEquals(new BigDecimal("2.0000"),result.get("profit"));
            assertEquals(new BigDecimal("28.5714"),result.get("marginPct"));
            pricing.rule(new PricingController.Rule("试算",BigDecimal.valueOf(25),BigDecimal.TEN,BigDecimal.ZERO,"TENTH",rid),admin);
            assertThrows(IllegalArgumentException.class,()->pricing.quote("SKU",sku,input,admin));
            assertThrows(IllegalArgumentException.class,()->pricing.rule(new PricingController.Rule("错",BigDecimal.valueOf(90),BigDecimal.ZERO,BigDecimal.ZERO,"CENT",null),admin));
            assertEquals(1,items(pricing.context("SKU",sku,admin).data(),"history").size());
            db.update("INSERT INTO warehouse_goods_costs(warehouse_id,warehouse_goods_id,quantity,total_cost,average_unit_cost) VALUES(1,?,10,25,2.5)",good);
            db.update("INSERT INTO package_location_costs(warehouse_id,material_id,located_qty,total_cost,average_unit_cost) SELECT 1,id,10,2,0.2 FROM package_materials WHERE material_code='B47'");
            assertEquals(new BigDecimal("5.3000"),controller.costPreview(sku,null,admin).data().get("total"));
            var service=new com.lue.erp.warehouse.FulfillmentGoodsService(db,new ObjectMapper());
            for(String type:List.of("JIT_ORDER","PLATFORM_WAREHOUSE_STOCKING")){
                db.update("INSERT INTO fulfillment_documents(document_no,document_type,shop_identifier,source_document_id) VALUES(?,?,'Shop47',?)","P47"+type,type,type);
                long doc=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                db.update("INSERT INTO fulfillment_document_items(document_id,source_line_key,platform_sku,ordered_qty,sku_id) VALUES(?,'p47','P47',3,?)",doc,sku);
                long item=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                db.update("INSERT INTO fulfillment_dispatches(dispatch_no,document_id,dispatch_sequence,idempotency_key,warehouse_id,created_by) VALUES(?,?,1,?,1,1)","D47"+type,doc,type);
                long dispatch=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                db.update("INSERT INTO fulfillment_dispatch_items(dispatch_id,document_item_id,planned_qty) VALUES(?,?,3)",dispatch,item);
                var suggested=service.packageSuggestions(dispatch,1,Map.of(item,BigDecimal.valueOf(3)));
                assertEquals(2,suggested.size());
                assertEquals(0,BigDecimal.valueOf(6).compareTo((BigDecimal)suggested.get(1).get("suggestedQty")));
            }
        });
    }

    @Test void purchaseFeesUseConfirmedQuantityValueOrWeight(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            var proc=new com.lue.erp.warehouse.GoodsProcurementController(db,context.getBean(AuthService.class),new ObjectMapper());
            long a=goods("freightA"),b=goods("freightB");
            db.update("INSERT INTO suppliers(supplier_code,supplier_name) VALUES('S46','supplier46')");
            long supplier=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            var lines=List.of(Map.of("goodsId",a,"quantity",1,"suggestedPrice",6,"weightG",10),
                    Map.of("goodsId",b,"quantity",2,"suggestedPrice",1,"weightG",20));
            for(var basis:List.of("VALUE","QUANTITY","WEIGHT")){
                long order=((Number)proc.create(Map.of("supplierId",supplier,"warehouseId",1,"items",lines,
                        "freight",10,"extra",2,"basis",basis,"idempotencyKey","fee46"+basis),admin).data().get("id")).longValue();
                var saved=items(proc.purchase(order,admin).data(),"items");
                BigDecimal expected=new BigDecimal(switch(basis){case "VALUE"->"9";case "WEIGHT"->"2.4";default->"4";});
                assertEquals(0,expected.compareTo((BigDecimal)((Map<?,?>)saved.get(0).get("charge")).get("allocated")));
                proc.confirm(order,Map.of("idempotencyKey","confirm46"+basis,"items",List.of(
                        Map.of("itemId",saved.get(0).get("id"),"confirmedQty",1),
                        Map.of("itemId",saved.get(1).get("id"),"confirmedQty",0))),admin);
                var confirmed=items(proc.purchase(order,admin).data(),"items");
                assertEquals(0,new BigDecimal("12").compareTo((BigDecimal)((Map<?,?>)confirmed.get(0).get("charge")).get("allocated")));
            }
        });
    }

    @Test void selectionTemplatesCopyPackingWithoutChangingCosts(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            var desk=new SelectionController(db,context.getBean(AuthService.class));
            long cat=db.queryForObject("SELECT id FROM goods_categories WHERE code='TZ'",Long.class);
            var pack=new SelectionController.Packing("卷","贴",500,BigDecimal.TEN,null,null,new BigDecimal("15.5"));
            var specs=List.of(new SelectionController.Spec("2Rolls",BigDecimal.valueOf(2)));
            var template=new SelectionController.Template("卷贴","500 贴/卷",pack,specs);
            assertThrows(AccessDeniedException.class,()->desk.template(cat,template,denied));
            assertThrows(IllegalArgumentException.class,()->desk.template(cat,new SelectionController.Template("错","规格",
                    new SelectionController.Packing("卷","贴",0,null,null,null,null),specs),admin));
            long tid=desk.template(cat,template,admin).data();
            assertThrows(IllegalArgumentException.class,()->desk.template(cat,template,admin));
            assertEquals(template,desk.templates(cat,admin).data().get(0).get("data"));
            var bound=new SelectionFlowController.Plan(plan52().ruleId(),BigDecimal.ZERO,List.of(),java.util.Map.of("2Rolls",new BigDecimal("3.25")),BigDecimal.ONE);
            desk.bindPrice(tid,bound,admin);
            var applied=(SelectionController.Template)desk.templates(cat,admin).data().get(0).get("data");
            assertEquals(bound.profits(),applied.profits());
            assertEquals(bound.factor(),applied.factor());
            assertEquals(bound.ruleId(),((SelectionController.Template)desk.templates(cat,admin).data().get(0).get("data")).ruleId());
            String url="https://detail.1688.com/offer/7777043.html";
            desk.add(new SelectionController.Batch(List.of(url)),admin);
            long id=db.queryForObject("SELECT id FROM selection_candidates WHERE source_url=?",Long.class,url);
            desk.save(id,new SelectionController.Draft(0,"贴纸","Stickers",cat,template.specification(),new BigDecimal("2.25"),"","SUBMIT",
                    specs,List.of(1L),List.of(),pack,bound),admin);
            assertEquals(new BigDecimal("7.75"),SelectionFlowController.snapshot(db,id).supply().get(0).price());
            desk.archive(tid,admin);
            assertTrue(desk.templates(cat,admin).data().isEmpty());
            var saved=desk.details(id,admin).data();
            assertEquals(pack,saved.get("packing"));
            var pricing=new PricingController(db,context.getBean(AuthService.class),controller);
            long rid=pricing.rule(new PricingController.Rule("选品",BigDecimal.valueOf(2),BigDecimal.valueOf(70),BigDecimal.ZERO,"TENTH",null),admin).data();
            var input=new PricingController.Quote(rid,null,1L,"2Rolls",new BigDecimal("0.1"),BigDecimal.valueOf(4),null,"",new BigDecimal("4.50"),false,new BigDecimal("1.6"),BigDecimal.valueOf(100));
            var result=pricing.quote("XP",id,input,admin).data();
            assertEquals(new BigDecimal("6.2"),result.get("suggested"));
            assertEquals(new BigDecimal("1.6000"),result.get("profit"));
            assertTrue(items(pricing.context("XP",id,admin).data(),"history").isEmpty());
            db.update("UPDATE selection_candidates SET purchase_price=1.50 WHERE id=?",id);
            long daily=pricing.rule(new PricingController.Rule("七折",BigDecimal.ONE,BigDecimal.valueOf(80),BigDecimal.ZERO,"CENT",null),admin).data();
            var manual=new PricingController.Quote(daily,null,1L,"2Rolls",BigDecimal.ZERO,null,null,"",BigDecimal.valueOf(3),true,BigDecimal.valueOf(2),BigDecimal.valueOf(70));
            var seven=pricing.quote("XP",id,manual,admin).data();
            assertEquals(new BigDecimal("7.15"),seven.get("suggested"));
            assertEquals(new BigDecimal("2.0050"),seven.get("profit"));
            var record=items(pricing.context("XP",id,admin).data(),"history").get(0);
            assertEquals(new BigDecimal("70.0000"),record.get("discount"));
            assertEquals(new BigDecimal("2.0000"),record.get("targetProfit"));
            assertThrows(IllegalArgumentException.class,()->pricing.rule(new PricingController.Rule("超限",BigDecimal.ZERO,BigDecimal.valueOf(101),BigDecimal.ZERO,"CENT",null),admin));
            assertEquals(0,new BigDecimal("4.50").compareTo((BigDecimal)items(saved,"specs").get(0).get("cost")));
            var wrong=new SelectionReviewController.Review(1,"APPROVE","",1L,"包","JIT",List.of(new SalesSpecController.Shop(1,"A")));
            assertThrows(IllegalArgumentException.class,()->context.getBean(SelectionReviewController.class).review(id,wrong,admin,request));
        });
    }

    @Test void selectionUsesTemporaryCodesAndDoesNotCreateGoods(){
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            var desk=new SelectionController(db,context.getBean(AuthService.class));
            var batch=new SelectionController.Batch(List.of("https://detail.1688.com/offer/1234567.html?spm=x",
                "https://m.1688.com/offer/1234567.html","javascript:bad","https://example.org/item?id=2"));
            assertThrows(AccessDeniedException.class,()->desk.add(batch,denied));
            var before=db.queryForObject("SELECT COUNT(*) FROM goods_code_issues",Long.class);
            var result=items(desk.add(batch,admin).data(),"items");
            assertEquals("新增",result.get(0).get("state"));
            assertEquals("已存在",result.get(1).get("state"));
            assertEquals(result.get(0).get("code"),result.get(1).get("code"));
            assertEquals("无效链接",result.get(2).get("state"));
            desk.add(batch,admin);
            assertEquals(2L,desk.list("","","desc",1,admin).data().get("total"));
            var row=items(desk.list("1234567","DRAFT","desc",1,admin).data(),"items").get(0);
            long id=((Number)row.get("id")).longValue();
            var cat=db.queryForObject("SELECT id FROM goods_categories WHERE code='TZ'",Long.class);
            db.update("INSERT INTO image_assets(source_type,object_key,created_by) VALUES('UPLOAD','test40',1)");
            long asset=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            var specs=List.of(new SelectionController.Spec("1Roll",BigDecimal.ONE),new SelectionController.Spec("2Rolls",BigDecimal.valueOf(2)));
            var submit=new SelectionController.Draft(0,"贴纸","Stickers",cat,"500 贴",new BigDecimal("2.25"),"","SUBMIT",
                specs,List.of(1L,2L),List.of(new SelectionController.Photo(asset,"REFERENCE")),null,plan52());
            assertThrows(IllegalArgumentException.class,()->desk.save(id,new SelectionController.Draft(0,"","",cat,"",null,"","SAVE",
                List.of(specs.get(0),new SelectionController.Spec("1ROLL",BigDecimal.ONE)),null,null),admin));
            assertThrows(IllegalArgumentException.class,()->desk.save(id,new SelectionController.Draft(0,"","",null,"",null,"","SUBMIT",null,null,null),admin));
            desk.save(id,submit,admin);
            var saved=desk.details(id,admin).data();
            assertEquals(2,((List<?>)saved.get("shops")).size());
            assertEquals(1,items(saved,"photos").size());
            assertEquals(0,new BigDecimal("4.50").compareTo((BigDecimal)items(saved,"specs").get(1).get("cost")));
            assertThrows(IllegalArgumentException.class,()->desk.save(id,submit,admin));
            assertEquals(1L,desk.list(row.get("code").toString(),"READY","desc",1,admin).data().get("total"));
            desk.save(id,new SelectionController.Draft(1,null,null,null,null,null,null,"WITHDRAW",null,null,null),admin);
            assertEquals(2L,desk.list("","DRAFT","desc",1,admin).data().get("total"));
            assertThrows(IllegalArgumentException.class,()->desk.deleteDraft(id,1,admin));
            desk.deleteDraft(id,2,admin);
            assertEquals(1L,desk.list("","DRAFT","asc",1,admin).data().get("total"));
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM image_assets WHERE id=?",Integer.class,asset));
            assertEquals(before,db.queryForObject("SELECT COUNT(*) FROM goods_code_issues",Long.class));
        });
    }

    @Test void multipleSkusShareGoodsAndOneSkuExpandsSeveralGoods() {
        long cup=goods("Cup"),accessory=goods("Accessory"),replacement=goods("Alternative cup");
        long a=sku(),b=sku();
        long first=version(a,List.of(line(cup,"1",null),line(accessory,"2.5",null),line(replacement,"1.25",0)),"First composition");
        version(b,List.of(line(cup,"2",null)),"Shared goods");
        assertEquals(2,db.queryForObject("SELECT COUNT(DISTINCT version_id) FROM sku_composition_items WHERE warehouse_goods_id=?",Integer.class,cup));
        Map<String,Object> result=controller.preview(a,new BigDecimal("3"),"2026-10-15",first,admin).data();
        List<Map<String,Object>> expanded=items(result,"items");
        assertEquals(2,expanded.size(),"Alternatives are not counted as additional goods demand");
        assertEquals(0,new BigDecimal("3").compareTo((BigDecimal)expanded.get(0).get("requiredQuantity")));
        assertEquals(0,new BigDecimal("7.5").compareTo((BigDecimal)expanded.get(1).get("requiredQuantity")));
        assertEquals(0,new BigDecimal("3.75").compareTo((BigDecimal)items(expanded.get(0),"alternatives").get(0).get("requiredQuantity")));
    }

    @Test void oldVersionContentsSurviveDeactivationAndNewVersion() {
        long sku=sku(),g=goods("History");long v1=version(sku,List.of(line(g,"1",null)),"Original reason");
        List<Map<String,Object>> before=db.queryForList("SELECT * FROM sku_composition_items WHERE version_id=?",v1);
        assertThrows(IllegalArgumentException.class,()->version(sku,List.of(line(g,"2",null)),"Overlapping version"));
        controller.deactivateVersion(sku,v1,Map.of("reason","Revised product"),admin,request);
        long v2=version(sku,List.of(line(g,"2",null)),"Second version");
        assertNotEquals(v1,v2);assertEquals(before,db.queryForList("SELECT * FROM sku_composition_items WHERE version_id=?",v1));
        Map<String,Object> stored=db.queryForMap("SELECT * FROM sku_composition_versions WHERE id=?",v1);
        assertEquals("Original reason",stored.get("change_reason"));assertEquals("Revised product",stored.get("deactivation_reason"));assertNotNull(stored.get("deactivated_at"));
        assertEquals(2,items(controller.versions(sku,admin).data(),"versions").size());
        assertEquals(v1,controller.preview(sku,BigDecimal.ONE,null,v1,admin).data().get("versionId"));
        assertEquals(v2,controller.preview(sku,BigDecimal.ONE,null,null,admin).data().get("versionId"));
        assertThrows(DataIntegrityViolationException.class,()->db.update("DELETE FROM warehouse_goods WHERE id=?",g));
        assertThrows(DataIntegrityViolationException.class,()->db.update("DELETE FROM sku_composition_versions WHERE id=?",v1));
    }

    @Test void invalidRelationshipsAndQuantitiesCannotCreateVersions() {
        long sku=sku(),g=goods("Validated"),other=goods("Other");
        for(List<Map<String,Object>> rows:List.of(List.of(line(g,"0",null)),List.of(line(g,"1",null),line(g,"2",null)),List.of(line(g,"1",null),line(g,"1",0)),List.of(line(g,"1",null),line(other,"1",9))))assertThrows(IllegalArgumentException.class,()->version(sku,rows,"Invalid"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM sku_composition_versions WHERE sku_id=?",Integer.class,sku));
        controller.deactivateGoods(g,admin,request);
        assertThrows(IllegalArgumentException.class,()->version(sku,List.of(line(g,"1",null)),"Inactive goods"));
    }

    @Test void goodsAreUniqueAndReferencedUnitsRemainStable() {
        long g=goods("Stable"),sku=sku();
        Map<String,Object> body=goodsBody("Stable");body.put("goodsCode",db.queryForObject("SELECT goods_code FROM warehouse_goods WHERE id=?",String.class,g));
        assertThrows(DataIntegrityViolationException.class,()->controller.createGoods(body,admin,request));
        version(sku,List.of(line(g,"1",null)),"Unit is fixed");body.put("unit","box");
        assertThrows(IllegalArgumentException.class,()->controller.updateGoods(g,body,admin,request));
        body.put("unit","piece");body.put("referencePurchasePrice","999999999999999.0000");
        assertThrows(IllegalArgumentException.class,()->controller.updateGoods(g,body,admin,request));
    }

    @Test void permissionsAndAuditAreEnforcedAndFailuresRollBack() {
        assertThrows(AccessDeniedException.class,()->controller.createGoods(goodsBody("Forbidden"),denied,request));
        assertThrows(AccessDeniedException.class,()->controller.versions(1,denied));
        MockHttpServletRequest invalidAudit=new MockHttpServletRequest();invalidAudit.setRemoteAddr("x".repeat(60));
        int goodsBefore=db.queryForObject("SELECT COUNT(*) FROM warehouse_goods",Integer.class);
        assertThrows(IllegalStateException.class,()->controller.createGoods(goodsBody("Audit rollback"),admin,invalidAudit));
        assertEquals(goodsBefore,db.queryForObject("SELECT COUNT(*) FROM warehouse_goods",Integer.class));
        long sku=sku(),g=goods("Audit component");
        assertThrows(IllegalStateException.class,()->controller.createVersion(sku,Map.of("changeReason","Audit rollback","items",List.of(line(g,"1",null))),admin,invalidAudit));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM sku_composition_versions WHERE sku_id=?",Integer.class,sku));
        long v=version(sku,List.of(line(g,"1",null)),"Audit success");controller.deactivateVersion(sku,v,Map.of("reason","Test complete"),admin,request);
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM operation_logs WHERE resource_type='sku_composition_version' AND resource_id=?",Integer.class,String.valueOf(v)));
    }

    @Test void concurrentAppendsAllocateDifferentVersionNumbers() throws Exception {
        long sku=sku(),g=goods("Concurrent");ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Map<String,Object>> action=()->controller.createVersion(sku,Map.of("changeReason","Concurrent archive","status","INACTIVE","items",List.of(line(g,"1",null))),admin,request).data();
            List<Future<Map<String,Object>>> results=pool.invokeAll(List.of(action,action));
            Set<Object> numbers=new HashSet<>();for(Future<Map<String,Object>> result:results)numbers.add(result.get(15,TimeUnit.SECONDS).get("versionNo"));
            assertEquals(Set.of(1,2),numbers);
        } finally {pool.shutdownNow();}
    }

    @Test void httpDetailsAreNotLimitedToFirstHundredSkusAndDeletionIsUnavailable() throws Exception {
        for(int i=0;i<105;i++)sku();
        mvc.perform(get("/api/skus/1/product-details")).andExpect(status().isOk()).andExpect(jsonPath("$.data.internalSku").value("LEGACY"));
        long sku=sku(),g=goods("HTTP");long v=version(sku,List.of(line(g,"1.5",null)),"HTTP preview");
        mvc.perform(get("/api/skus/"+sku+"/compositions/preview").param("quantity","2").param("versionId",String.valueOf(v))).andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].requiredQuantity").value(3));
        mvc.perform(delete("/api/warehouse-goods/"+g)).andExpect(status().isMethodNotAllowed());
        mvc.perform(put("/api/skus/"+sku+"/compositions/"+v).contentType("application/json").content("{}" )).andExpect(status().isNotFound());
    }

    private long goods(String name){return ((Number)controller.createGoods(goodsBody(name),admin,request).data().get("id")).longValue();}
    private Map<String,Object> goodsBody(String name){return new LinkedHashMap<>(Map.of("goodsCode","ACCEPT-"+(++sequence),"goodsName",name,"unit","piece","referencePurchasePrice","3.1234","status","ACTIVE"));}
    private long sku(){db.update("INSERT INTO skus(internal_sku,product_name) VALUES (?,?)","ACCEPT-SKU-"+(++sequence),"Acceptance SKU");return db.queryForObject("SELECT MAX(id) FROM skus",Long.class);}
    private long version(long sku,List<Map<String,Object>>rows,String reason){return ((Number)controller.createVersion(sku,Map.of("changeReason",reason,"items",rows),admin,request).data().get("id")).longValue();}
    private Map<String,Object> line(long g,String qty,Integer parent){Map<String,Object>row=new LinkedHashMap<>();row.put("warehouseGoodsId",g);row.put("quantity",qty);row.put("substituteForIndex",parent);return row;}
    @SuppressWarnings("unchecked") private List<Map<String,Object>> items(Map<String,Object> data,String key){return (List<Map<String,Object>>)data.get(key);}
    private Map<String,List<Map<String,Object>>> snapshot(){Map<String,List<Map<String,Object>>>result=new LinkedHashMap<>();for(String table:List.of("inventory_stocks","inventory_flows","package_stocks","package_flows","purchase_orders","purchase_order_items","purchase_receipts","order_summaries","fulfillment_documents","fulfillment_dispatches","sku_profit_daily","settlement_summaries","other_cost_imports"))result.put(table,db.queryForList("SELECT * FROM "+table+" ORDER BY id"));result.put("legacy_sku",db.queryForList("SELECT * FROM skus WHERE id=1"));return result;}
}
