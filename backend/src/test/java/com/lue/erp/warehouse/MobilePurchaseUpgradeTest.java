package com.lue.erp.warehouse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="LUE_GOODS_TEST_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MobilePurchaseUpgradeTest {
    @Configuration @EnableTransactionManagement static class Config {
        @Bean JdbcTemplate db(DataSource ds){return new JdbcTemplate(ds);}
        @Bean DataSourceTransactionManager transactions(DataSource ds){return new DataSourceTransactionManager(ds);}
        @Bean AuthService auth(JdbcTemplate db){return new AuthService(db,new BCryptPasswordEncoder());}
        @Bean GoodsProcurementController goods(JdbcTemplate db,AuthService auth){return new GoodsProcurementController(db,auth,new ObjectMapper());}
    }
    private JdbcTemplate db;
    private GoodsProcurementController service;
    private AnnotationConfigApplicationContext context;
    private AuthUser user;
    private long good;

    @BeforeAll void init(){
        String url=System.getenv("LUE_GOODS_TEST_URL");assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:33483/lue_goods_acceptance?"));
        String schema="lue_goods_acceptance_"+Long.toUnsignedString(System.nanoTime());
        new JdbcTemplate(new DriverManagerDataSource(url.replace("/lue_goods_acceptance?","/mysql?"),"root","")).execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        DataSource ds=new DriverManagerDataSource(url.replace("/lue_goods_acceptance?","/"+schema+"?"),"root","");db=new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("49").cleanDisabled(true).load().migrate();
        db.update("INSERT INTO users(id,username,password_hash,display_name) VALUES (1,'goods-admin','unused','Goods Admin')");
        db.update("INSERT INTO roles(id,code,name) VALUES (1,'ADMIN','Admin')");
        db.update("INSERT INTO user_roles(user_id,role_id) VALUES (1,1)");
        db.update("INSERT INTO skus(id,internal_sku,product_name,purchase_price) VALUES (1,'OLD-GOODS','Old',12.3456)");
        db.update("INSERT INTO inventory_stocks(sku_id,warehouse_id,available_qty) VALUES (1,1,7.0000)");
        List<Map<String,Object>> legacy=db.queryForList("SELECT * FROM inventory_stocks");
        Flyway flyway=Flyway.configure().dataSource(ds).cleanDisabled(true).load();flyway.migrate();flyway.validate();
        assertEquals(legacy,db.queryForList("SELECT * FROM inventory_stocks"));
        db.update("INSERT IGNORE INTO role_permissions(role_id,permission_id) SELECT 1,id FROM permissions WHERE code IN ('menu.purchases','warehouse.location_stock.view','warehouse.goods.purchase','warehouse.goods.putaway','warehouse.goods.move','warehouse.goods.outbound','menu.fulfillment','button.fulfillment.operate')");
        db.update("INSERT INTO suppliers(id,supplier_code,supplier_name) VALUES (1,'GS','Supplier')");
        db.update("INSERT INTO warehouse_goods(goods_code,goods_name,unit,reference_purchase_price) VALUES ('GOOD-1','Goods','pcs',99.0000)");good=Objects.requireNonNull(db.queryForObject("SELECT id FROM warehouse_goods WHERE goods_code='GOOD-1'",Long.class));
        context=new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class,()->ds);
        context.register(Config.class);
        context.refresh();
        service=context.getBean(GoodsProcurementController.class);
        user=context.getBean(AuthService.class).loadUser(1);
    }

    @AfterAll void close(){if(context!=null)context.close();}

    @Test void mobileOrderCanBeReadBackAndRetried(){
        assertFalse(((List<?>)service.lookups(user).data().get("goods")).isEmpty());
        var request=Map.<String,Object>of("idempotencyKey","mobile-50","supplierId",1,"warehouseId",1,
            "freight",3,"extra",0,"basis","VALUE","items",List.of(Map.of("goodsId",good,"quantity",2,"suggestedPrice",9)));
        var result=service.create(request,user).data();
        long id=((Number)result.get("id")).longValue();
        assertEquals(result.get("poNo"),service.purchase(id,user).data().get("poNo"));
        assertEquals(result.get("poNo"),service.create(request,user).data().get("poNo"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM purchase_orders",Integer.class));
        assertEquals(7,db.queryForObject("SELECT available_qty FROM inventory_stocks WHERE sku_id=1",Integer.class));
    }
}
