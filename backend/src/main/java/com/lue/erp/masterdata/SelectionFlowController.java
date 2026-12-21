package com.lue.erp.masterdata;

import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.math.*;
import java.util.*;

@RestController
@RequestMapping("/api/selection/flow")
public class SelectionFlowController {
    private final JdbcTemplate db;
    private final AuthService auth;
    public SelectionFlowController(JdbcTemplate db,AuthService auth){this.db=db;this.auth=auth;}
    public record Change(long shopId,String suffix,BigDecimal price){}
    public record Plan(Long ruleId,BigDecimal packaging,List<Change> overrides,
                       Map<String,BigDecimal> profits,BigDecimal factor){
        public Plan(Long ruleId,BigDecimal packaging,List<Change> overrides){this(ruleId,packaging,overrides,null,null);}
    }
    public record Line(long shopId,String suffix,BigDecimal suggested,BigDecimal price){}
    public record Supply(String suffix,BigDecimal cost,BigDecimal targetProfit,BigDecimal discount,BigDecimal suggested,BigDecimal price){}
    public record Snapshot(Plan plan,List<Line> lines,List<Supply> supply){}
    public record Estimate(BigDecimal price,List<Long> shops,List<SelectionController.Spec> specs,Plan plan){}
    public record Progress(long revision,String stage,String folder){}
    public record Claim(long revision,String claimKey){}
    public record Receipt(long revision,String draftId,String claimKey){}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    private void worker(AuthUser u){auth.requirePermission(u.id(),"selection.robot");}
    @GetMapping("/rules")
    public ApiResponse<?> rules(@AuthenticationPrincipal AuthUser u){
        auth.requirePermission(u.id(),"pricing.quote");
        auth.requirePermission(u.id(),"selection.view");
        var rows=db.queryForList("""
            SELECT r.id,r.name,r.version_no versionNo,r.discount_pct discount,r.target_profit targetProfit,r.fixed_cost fixedCost,r.rounding
            FROM pricing_rules r WHERE r.discount_pct IS NOT NULL AND NOT EXISTS
            (SELECT 1 FROM pricing_rules n WHERE n.name=r.name AND n.version_no>r.version_no) ORDER BY r.name
            """);
        rows.add(0,Map.of("id",-1L,"name","基础公式","versionNo",1,"discount",70,"targetProfit",2,"fixedCost",0));
        var selected=defaultRule(db);
        for(var row:rows)if(row.get("id").equals(selected)){
            var first=new LinkedHashMap<>(row);
            first.put("isDefault",true);
            rows.set(rows.indexOf(row),first);
            break;
        }
        return ApiResponse.ok(rows);
    }
    static Long defaultRule(JdbcTemplate db){
        return db.queryForObject("""
            SELECT COALESCE((SELECT MAX(n.id) FROM pricing_rules n JOIN pricing_rules r ON r.name=n.name
                WHERE r.id=d.rule_id AND n.fixed_cost=0 AND n.rounding='CENT' AND n.discount_pct>0
                AND NOT EXISTS (SELECT 1 FROM pricing_rules v WHERE v.name=n.name AND v.version_no>n.version_no)),-1)
            FROM selection_price_default d WHERE d.id=1
            """,Long.class);
    }
    public record DefaultRule(long ruleId){}
    @PostMapping("/default") @Transactional
    public ApiResponse<Long> setDefault(@RequestBody DefaultRule input,@AuthenticationPrincipal AuthUser u){
        auth.requirePermission(u.id(),"selection.view");
        auth.requirePermission(u.id(),"pricing.rules");
        auth.requirePermission(u.id(),"pricing.quote");
        var r=rule(db,input.ruleId());
        check(((BigDecimal)r.get("fixed_cost")).signum()==0&&"CENT".equals(r.get("rounding")),"默认公式需使用零固定费用及向上取到分");
        db.update("UPDATE selection_price_default SET rule_id=?,updated_by=? WHERE id=1",input.ruleId()==-1?null:input.ruleId(),u.id());
        return ApiResponse.ok(input.ruleId());
    }
    static Map<String,Object> rule(JdbcTemplate db,long id){
        if(id==-1)return Map.of("target_profit",BigDecimal.valueOf(2),"discount_pct",BigDecimal.valueOf(70),"rounding","CENT","fixed_cost",BigDecimal.ZERO);
        var rows=db.queryForList("""
            SELECT * FROM pricing_rules r WHERE id=? AND discount_pct>0 AND NOT EXISTS
            (SELECT 1 FROM pricing_rules n WHERE n.name=r.name AND n.version_no>r.version_no)
            """,id);
        check(!rows.isEmpty(),"定价模板已更新或不可用，请重新选择并核对价格");
        return rows.get(0);
    }
    static void validatePricing(List<SelectionController.Spec> specs,Map<String,BigDecimal> profits,BigDecimal factor){
        if(factor!=null)check(factor.signum()>0&&factor.compareTo(BigDecimal.ONE)<=0&&factor.stripTrailingZeros().scale()<=6,
            "折扣应大于 0 且不超过 1，最多六位小数");
        if(profits==null)return; // Existing snapshots and templates use the rule's profit.
        check(specs!=null&&profits.size()==specs.size()&&specs.size()<=100,"请核对每个规格的利润，绑定时规格须与模板一致");
        for(var spec:specs){
            var profit=spec==null||spec.suffix()==null?null:profits.get(spec.suffix());
            check(profit!=null&&profit.signum()>=0&&profit.stripTrailingZeros().scale()<=4&&profit.compareTo(BigDecimal.TEN.pow(10))<0,
                "每个规格需填写非负利润，最多四位小数，绑定时后缀须与模板一致");
        }
    }
    static Snapshot compute(JdbcTemplate db,Estimate e){
        var p=e.plan();
        check(p!=null&&p.ruleId()!=null,"请选择定价模板");
        var r=rule(db,p.ruleId());
        validatePricing(e.specs(),p.profits(),p.factor());
        var factor=p.factor()!=null?p.factor():((BigDecimal)r.get("discount_pct")).movePointLeft(2);
        var pack=Objects.requireNonNullElse(p.packaging(),BigDecimal.ZERO);
        check(pack.signum()>=0&&pack.scale()<=4&&pack.precision()<=14,"请核对单件包装费");
        var lines=new ArrayList<Line>();
        var supply=new ArrayList<Supply>();
        var edits=new HashMap<String,BigDecimal>();
        if(p.overrides()!=null)for(var c:p.overrides()){
            check(c!=null&&c.price()!=null&&c.price().signum()>0&&c.price().scale()<=2&&c.price().compareTo(BigDecimal.TEN.pow(16))<0,"修改价必须大于零且最多两位小数");
            check(edits.put(c.shopId()+":"+c.suffix(),c.price())==null,"请勿重复改价");
        }
        var shops=e.shops()==null?List.<Long>of():e.shops();
        if(e.price()!=null&&e.specs()!=null){
            check(shops.size()<=200&&e.specs().size()<=100,"规格或店铺数量超限");
            for(var s:e.specs()){
                check(s!=null&&s.units()!=null&&s.units().signum()>0&&s.suffix()!=null&&s.suffix().matches("[a-zA-Z0-9]{1,32}"),"请补齐销售规格后缀及用量");
                var base=e.price().multiply(s.units()).setScale(4,RoundingMode.HALF_UP);
                var profit=p.profits()==null?(BigDecimal)r.get("target_profit"):p.profits().get(s.suffix());
                var suggested=base.add(profit).divide(factor,2,RoundingMode.CEILING);
                var common=Objects.requireNonNullElse(edits.remove("0:"+s.suffix()),suggested);
                check(common.signum()>0&&common.compareTo(BigDecimal.TEN.pow(14))<0,"供货价须大于零且整数部分不超过 14 位");
                supply.add(new Supply(s.suffix(),base,profit,factor,suggested,common));
                for(var shop:shops){
                    check(shop!=null,"请选择有效店铺");
                    var price=Objects.requireNonNullElse(edits.remove(shop+":"+s.suffix()),common);
                    check(price.signum()>0&&price.compareTo(BigDecimal.TEN.pow(16))<0,"请核对定价范围");
                    lines.add(new Line(shop,s.suffix(),suggested,price));
                }
            }
        }
        check(edits.isEmpty(),"店铺或规格已变化，请重新核对改价");
        return new Snapshot(p,lines,supply);
    }
    @PostMapping("/estimate")
    public ApiResponse<Snapshot> estimate(@RequestBody Estimate e,@AuthenticationPrincipal AuthUser u){
        auth.requirePermission(u.id(),"selection.edit");
        auth.requirePermission(u.id(),"pricing.quote");
        return ApiResponse.ok(compute(db,e));
    }
    static void requireProcessed(JdbcTemplate db,long id){
        check(!db.queryForList("SELECT id FROM selection_candidates WHERE id=? AND image_stage='PROCESSED' AND price_snapshot IS NOT NULL",id).isEmpty(),
            "请先完成定价、图片采集及处理。旧待审记录请撤回补齐后重新提交");
    }
    static void bind(JdbcTemplate db,long id,long rev,String suffix,Object sku){
        var snapshot=snapshot(db,id);
        for(var line:snapshot.lines())if(line.suffix().equals(suffix)){
            int n=db.update("""
                INSERT INTO selection_listing_prices(candidate_id,revision,shop_id,sku_id,platform_sku,price)
                SELECT ?,?,shop_id,sku_id,platform_sku,? FROM shop_sku_mappings
                WHERE shop_id=? AND sku_id=? AND status='ACTIVE' AND is_deleted=FALSE
                """,id,rev,line.price(),line.shopId(),sku);
            check(n==1,"店铺 SKU 映射不唯一，已取消建档");
            db.update("INSERT IGNORE INTO selection_draft_tasks(candidate_id,shop_id,revision) VALUES(?,?,?)",id,line.shopId(),rev);
        }
    }
    static Snapshot snapshot(JdbcTemplate db,long id){
        return SelectionController.decode(db.queryForObject("SELECT CAST(price_snapshot AS CHAR CHARACTER SET utf8mb4) FROM selection_candidates WHERE id=?",String.class,id),Snapshot.class);
    }
    @GetMapping("/images") @Transactional(readOnly=true)
    public ApiResponse<?> images(@RequestParam(defaultValue="0") long after,@AuthenticationPrincipal AuthUser u){
        worker(u);
        var rows=db.queryForList("""
            SELECT id,revision,source_url url,title,english_title englishTitle,specification,image_stage stage,image_folder folder
            FROM selection_candidates WHERE id>? AND status='READY' AND image_stage IN ('PENDING','COLLECTED')
            ORDER BY id LIMIT 50
            """,after);
        for(var row:rows){
            long id=((Number)row.get("id")).longValue();
            row.put("prices",snapshot(db,id).lines());
            row.put("specs",specs(id));
        }
        return ApiResponse.ok(rows);
    }
    private List<Map<String,Object>> specs(long id){
        return db.queryForList("SELECT suffix,units,weight_kg weightKg,length_cm lengthCm,width_cm widthCm,height_cm heightCm FROM selection_specs WHERE candidate_id=? ORDER BY position_no",id);
    }
    @PostMapping("/images/{id}") @Transactional
    public ApiResponse<?> progress(@PathVariable long id,@RequestBody Progress input,@AuthenticationPrincipal AuthUser u){
        worker(u);
        String folder=Objects.toString(input.folder(),"").trim();
        check(!folder.isEmpty()&&folder.length()<=500,"请提供本地文件夹路径");
        var rows=db.queryForList("SELECT image_stage,image_folder FROM selection_candidates WHERE id=? AND revision=? AND status='READY' FOR UPDATE",id,input.revision());
        check(!rows.isEmpty(),"任务已失效，请重新取数");
        var old=rows.get(0);
        if(Objects.equals(input.stage(),old.get("image_stage"))&&folder.equals(old.get("image_folder")))return ApiResponse.ok(input.stage());
        check(("PENDING".equals(old.get("image_stage"))&&"COLLECTED".equals(input.stage()))||
            ("COLLECTED".equals(old.get("image_stage"))&&"PROCESSED".equals(input.stage())),"不能跳步或回退图片状态");
        db.update("UPDATE selection_candidates SET image_stage=?,image_folder=?,image_operator=?,image_updated_at=NOW() WHERE id=?",input.stage(),folder,u.id(),id);
        return ApiResponse.ok(input.stage());
    }
    @GetMapping("/drafts") @Transactional(readOnly=true)
    public ApiResponse<?> drafts(@RequestParam(defaultValue="0") long after,@AuthenticationPrincipal AuthUser u){
        worker(u);
        var rows=db.queryForList("""
            SELECT t.id taskId,t.candidate_id candidateId,t.shop_id shopId,t.revision,IF(t.claim_key IS NULL,0,1) claimed,s.shop_name shopName,s.shop_identifier shopIdentifier,
              c.title,c.english_title englishTitle,c.source_url url,c.image_folder folder,c.specification
            FROM selection_draft_tasks t JOIN selection_candidates c ON c.id=t.candidate_id
            JOIN shops s ON s.id=t.shop_id AND s.status='ACTIVE' AND s.is_deleted=FALSE
            WHERE t.id>? AND t.draft_id IS NULL AND c.status='APPROVED' AND c.image_stage='PROCESSED' AND c.revision=t.revision
            ORDER BY t.id LIMIT 50
            """,after);
        for(var row:rows){
            var prices=db.queryForList("""
                SELECT p.price,s.weight weightKg,p.platform_sku platformSku,s.internal_sku internalSku,s.specification,s.length lengthCm,s.width widthCm,s.height heightCm,
                EXISTS(SELECT 1 FROM shop_sku_mappings m WHERE m.sku_id=p.sku_id AND m.shop_id=p.shop_id
                 AND m.platform_sku=p.platform_sku AND m.is_deleted=FALSE AND m.status='ACTIVE') mapped
                FROM selection_listing_prices p JOIN skus s ON s.id=p.sku_id AND s.status='ACTIVE' AND s.is_deleted=FALSE
                WHERE p.candidate_id=? AND p.shop_id=? ORDER BY p.sku_id
                """,row.get("candidateId"),row.get("shopId"));
            var specs=specs(((Number)row.get("candidateId")).longValue());
            if(prices.size()==specs.size()&&!prices.isEmpty()&&prices.stream().allMatch(p->"1".equals(p.get("mapped").toString())||Boolean.TRUE.equals(p.get("mapped")))){
                row.put("skus",prices);
                row.put("specs",specs);
            }else row.put("blocked",true);
        }
        return ApiResponse.ok(rows);
    }
    @PostMapping("/drafts/{taskId}/claim") @Transactional
    public ApiResponse<?> claim(@PathVariable long taskId,@RequestBody Claim input,@AuthenticationPrincipal AuthUser u){
        worker(u);
        check(input.claimKey()!=null&&input.claimKey().matches("[A-Za-z0-9_-]{12,100}"),"请使用本次执行的唯一编号");
        var rows=db.queryForList("""
            SELECT t.claim_key,t.claimed_by FROM selection_draft_tasks t
            JOIN selection_candidates c ON c.id=t.candidate_id AND t.revision=c.revision
            JOIN shops sh ON sh.id=t.shop_id AND sh.is_deleted=FALSE AND sh.status='ACTIVE'
            WHERE t.id=? AND t.revision=? AND t.draft_id IS NULL AND c.status='APPROVED' AND c.image_stage='PROCESSED'
            AND NOT EXISTS(SELECT 1 FROM selection_listing_prices p WHERE p.candidate_id=t.candidate_id AND p.shop_id=t.shop_id
              AND NOT EXISTS(SELECT 1 FROM shop_sku_mappings m JOIN skus s ON s.id=m.sku_id AND s.status='ACTIVE' AND s.is_deleted=FALSE
                WHERE m.sku_id=p.sku_id AND m.shop_id=p.shop_id AND m.platform_sku=p.platform_sku AND m.is_deleted=FALSE AND m.status='ACTIVE'))
            FOR UPDATE
            """,taskId,input.revision());
        check(!rows.isEmpty(),"任务已结束或店铺与 SKU 已变化");
        var row=rows.get(0);
        if(row.get("claim_key")!=null){
            check(input.claimKey().equals(row.get("claim_key"))&&Objects.equals(u.id(),row.get("claimed_by")),"已有其他执行领取，请核对任务记录");
            return ApiResponse.ok("RESUME");
        }
        db.update("UPDATE selection_draft_tasks SET claim_key=?,claimed_by=?,claimed_at=NOW() WHERE id=?",input.claimKey(),u.id(),taskId);
        return ApiResponse.ok("CLAIMED");
    }
    @PostMapping("/drafts/{taskId}") @Transactional
    public ApiResponse<?> receipt(@PathVariable long taskId,@RequestBody Receipt input,@AuthenticationPrincipal AuthUser u){
        worker(u);
        String key=Objects.toString(input.draftId(),"").trim();
        check(!key.isEmpty()&&key.length()<=160,"请提供平台草稿编号");
        var rows=db.queryForList("SELECT draft_id FROM selection_draft_tasks WHERE id=? AND revision=? AND claimed_by=? AND BINARY claim_key=BINARY ? FOR UPDATE",taskId,input.revision(),u.id(),input.claimKey());
        check(!rows.isEmpty(),"无有效草稿任务");
        var prior=rows.get(0).get("draft_id");
        check(prior==null||key.equals(prior),"已关联其他草稿，请核实");
        if(prior==null)db.update("UPDATE selection_draft_tasks SET draft_id=?,completed_by=?,completed_at=NOW() WHERE id=?",key,u.id(),taskId);
        return ApiResponse.ok(key);
    }
}
