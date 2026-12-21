package com.lue.erp.masterdata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lue.erp.auth.AuthService;
import com.lue.erp.auth.AuthUser;
import com.lue.erp.common.api.ApiResponse;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/selection")
public class SelectionController {
    private final JdbcTemplate db;
    private final AuthService auth;
    public SelectionController(JdbcTemplate db,AuthService auth){this.db=db;this.auth=auth;}
    private void edit(AuthUser user){
        auth.requirePermission(user.id(),"selection.view");
        auth.requirePermission(user.id(),"selection.edit");
    }
    private static final String XP="CONCAT('XP-',LPAD(c.id,GREATEST(6,LENGTH(c.id)),'0'))";
    @GetMapping @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> list(@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="desc") String sort,@RequestParam(defaultValue="1") int page,
            @AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"selection.view");
        if(page<1||q.length()>300||!Set.of("","DRAFT","READY","APPROVED","PENDING_BIN").contains(status))throw new IllegalArgumentException("查询条件无效");
        String pending="c.status='APPROVED' AND c.source_only=FALSE AND NOT EXISTS (SELECT 1 FROM warehouse_goods_location_assignments a WHERE a.warehouse_goods_id=c.goods_id AND a.warehouse_id=c.warehouse_id AND a.is_primary_pick=TRUE AND a.status='ACTIVE')";
        String from=" FROM selection_candidates c JOIN users u ON u.id=c.owner_id LEFT JOIN goods_categories g ON g.id=c.category_id "+
            "LEFT JOIN warehouse_goods wg ON wg.id=c.goods_id LEFT JOIN warehouses w ON w.id=c.warehouse_id WHERE (?='' OR c.status=? OR (?='PENDING_BIN' AND "+pending+")) AND LOCATE(?,CONCAT_WS(' ', "+XP+",c.title,c.english_title,c.specification,c.source_url,c.source_key,g.name,wg.goods_code,u.display_name))>0";
        long total=db.queryForObject("SELECT COUNT(*)"+from,Long.class,status,status,status,q.trim());
        var items=db.queryForList("SELECT "+XP+" code,c.id,c.title,c.english_title englishTitle,c.source_url url,c.source_key sourceKey,"+
            "c.category_id categoryId,g.name category,c.specification,c.purchase_price price,c.notes,c.status,IF(c.source_only,1,0) sourceOnly,wg.goods_code goodsCode,w.warehouse_name warehouseName,IF("+pending+",1,0) pendingBin,c.revision,c.image_stage imageStage,(SELECT COUNT(*) FROM selection_draft_tasks t WHERE t.candidate_id=c.id AND t.draft_id IS NULL) pendingDrafts,(SELECT COUNT(*) FROM selection_specs sp WHERE sp.candidate_id=c.id) specCount,u.display_name owner,c.updated_at updatedAt"+
            from+" ORDER BY c.id "+("asc".equals(sort)?"ASC":"DESC")+" LIMIT 30 OFFSET ?",status,status,status,q.trim(),(page-1L)*30);
        if(auth.hasPermission(user.id(),"menu.images")&&!items.isEmpty()){
            var byId=new HashMap<Long,Map<String,Object>>();
            for(var item:items)byId.put(((Number)item.get("id")).longValue(),item);
            String marks=String.join(",",Collections.nCopies(items.size(),"?"));
            for(var photo:db.queryForList("""
                SELECT i.candidate_id,a.id,a.source_type sourceType,a.external_url externalUrl,a.status
                FROM selection_images i JOIN image_assets a ON a.id=i.asset_id
                WHERE i.purpose='REFERENCE' AND i.candidate_id IN (
                """+marks+") ORDER BY i.position_no",byId.keySet().toArray())){
                byId.get(((Number)photo.remove("candidate_id")).longValue()).putIfAbsent("reference",photo);
            }
        }
        return ApiResponse.ok(Map.of("items",items,"total",total,"categories",db.queryForList(
            "SELECT id,code,name FROM goods_categories WHERE enabled=TRUE ORDER BY code")));
    }

    static String key(String url){
        if(url.length()>2048)return null;
        URI uri;
        try{uri=URI.create(url);}catch(IllegalArgumentException e){return null;}
        if(uri.getHost()==null||uri.getUserInfo()!=null||!("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme())))return null;
        String host=uri.getHost().toLowerCase(Locale.ROOT);
        String path=uri.getRawPath();
        String[] pair=host.split("\\.");
        String site=pair.length>=2?pair[pair.length-2]+"."+pair[pair.length-1]:host;
        if(site.equals("1688.com")||site.equals("aliexpress.com")){
            var m=Pattern.compile(site.equals("1688.com")?"/offer/([0-9]+)(?:\\.html)?/?$":"/item/([0-9]+)(?:\\.html)?/?$").matcher(path);
            if(m.find()&&m.group(1).length()<64)return site+":"+m.group(1);
        }
        var query=new ArrayList<String>();
        for(String item:Objects.toString(uri.getRawQuery(),"").split("&")){
            if(item.isBlank()||item.matches("(?i)(utm_[^=]*|spm|scm|fbclid|gclid)=.*"))continue;
            if((site.equals("taobao.com")||site.equals("tmall.com"))&&path.endsWith("/item.htm")&&item.matches("id=[0-9]{1,60}"))
                return site+":"+item.substring(3);
            if(site.equals("yangkeduo.com")&&item.matches("goods_id=[0-9]{1,60}"))return site+":"+item.substring(9);
            query.add(item);
        }
        Collections.sort(query);
        String normalized=host+(uri.getPort()<0?"":":"+uri.getPort())+(path.isEmpty()?"/":path)+"?"+String.join("&",query);
        try{return "url:"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    public record Batch(List<String> links){}
    @PostMapping @Transactional
    public ApiResponse<Map<String,Object>> add(@RequestBody Batch batch,@AuthenticationPrincipal AuthUser user){
        edit(user);
        if(batch.links()==null||batch.links().isEmpty()||batch.links().size()>100)throw new IllegalArgumentException("每次请提交 1 至 100 条链接");
        var results=new ArrayList<Map<String,Object>>();
        int n=0;
        for(String value:batch.links()){
            n++;
            String url=Objects.toString(value,"").trim(),key=key(url);
            if(key==null){results.add(Map.of("line",n,"state","无效链接","url",url));continue;}
            try{
                db.update("INSERT INTO selection_candidates(source_url,source_key,owner_id,updated_by) VALUES(?,?,?,?)",url,key,user.id(),user.id());
                results.add(Map.of("line",n,"state","新增","url",url,"code",code(key)));
            }catch(org.springframework.dao.DuplicateKeyException duplicate){
                results.add(Map.of("line",n,"state","已存在","url",url,"code",code(key)));
            }
        }
        return ApiResponse.ok(Map.of("items",results));
    }
    private String code(String key){return db.queryForObject("SELECT "+XP+" FROM selection_candidates c WHERE source_key=? FOR UPDATE",String.class,key);}

    public record Spec(String suffix,BigDecimal units,BigDecimal lengthCm,BigDecimal widthCm,BigDecimal heightCm,BigDecimal weightKg){
        public Spec(String suffix,BigDecimal units,BigDecimal lengthCm,BigDecimal widthCm,BigDecimal heightCm){this(suffix,units,lengthCm,widthCm,heightCm,null);}
        public Spec(String suffix,BigDecimal units){this(suffix,units,null,null,null);}
    }
    public record MobileEntry(String url,Draft draft){}
    @PostMapping("/mobile") @Transactional
    public ApiResponse<Map<String,Object>> mobile(@RequestBody MobileEntry input,@AuthenticationPrincipal AuthUser user){
        edit(user);
        auth.requirePermission(user.id(),"menu.mobile");
        String url=Objects.toString(input.url(),"").trim(), source=key(url);
        if(source==null||input.draft()==null||input.draft().revision()!=0||!Set.of("SAVE","SUBMIT").contains(Objects.toString(input.draft().action(),"")))
            throw new IllegalArgumentException("请核对采购链接及资料");
        try{
            db.update("INSERT INTO selection_candidates(source_url,source_key,owner_id,updated_by) VALUES(?,?,?,?)",url,source,user.id(),user.id());
        }catch(org.springframework.dao.DuplicateKeyException e){
            throw new IllegalArgumentException("链接已存在于 "+code(source)+"，请在选品中心查看，原资料未修改");
        }
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        save(id,input.draft(),user);
        return ApiResponse.ok(Map.of("code",code(source),"id",id));
    }
    @GetMapping("/mobile-options")
    public ApiResponse<Map<String,Object>> mobileOptions(@AuthenticationPrincipal AuthUser user){
        edit(user);
        auth.requirePermission(user.id(),"menu.mobile");
        var result=new HashMap<String,Object>();
        result.put("categories",db.queryForList("SELECT id,code,name FROM goods_categories WHERE enabled=TRUE ORDER BY code"));
        if(auth.hasPermission(user.id(),"master.shops.view"))
            result.put("options",db.queryForList("SELECT s.id,s.shop_name name,p.prefix,1 enabled FROM shops s LEFT JOIN shop_sku_prefixes p ON p.shop_id=s.id WHERE s.status='ACTIVE' AND s.is_deleted=FALSE ORDER BY s.shop_name,s.id"));
        if(auth.hasPermission(user.id(),"menu.images"))result.put("photos",List.of());
        return ApiResponse.ok(result);
    }
    @PostMapping("/{id}/delete-draft") @Transactional
    public ApiResponse<Long> deleteDraft(@PathVariable long id,@RequestParam long revision,@AuthenticationPrincipal AuthUser user){
        edit(user);
        if(db.queryForList("SELECT id FROM selection_candidates WHERE id=? AND revision=? AND status='DRAFT' AND goods_id IS NULL FOR UPDATE",id,revision).isEmpty())
            throw new IllegalArgumentException("只能删除未被更改的草稿，请刷新列表");
        for(String table:List.of("selection_images","selection_specs","selection_shops","selection_reviews"))
            db.update("DELETE FROM "+table+" WHERE candidate_id=?",id);
        db.update("DELETE FROM selection_candidates WHERE id=?",id);
        return ApiResponse.ok(id);
    }

    public record Photo(Long id,String purpose){}
    public record Draft(long revision,String title,String englishTitle,Long categoryId,String specification,BigDecimal price,String notes,String action,
                        List<Spec> specs,List<Long> shops,List<Photo> photos,Packing packing,SelectionFlowController.Plan plan){
        public Draft(long revision,String title,String englishTitle,Long categoryId,String specification,BigDecimal price,String notes,
                String action,List<Spec> specs,List<Long> shops,List<Photo> photos,Packing packing){
            this(revision,title,englishTitle,categoryId,specification,price,notes,action,specs,shops,photos,packing,null);
        }
        public Draft(long revision,String title,String englishTitle,Long categoryId,String specification,BigDecimal price,String notes,
                String action,List<Spec> specs,List<Long> shops,List<Photo> photos){
            this(revision,title,englishTitle,categoryId,specification,price,notes,action,specs,shops,photos,null);
        }
    }
    public record Packing(String unit,String pieceUnit,Integer pieces,BigDecimal lengthCm,BigDecimal widthCm,
                          BigDecimal heightCm,BigDecimal weightG){}
    public record Template(String name,String specification,Packing packing,List<Spec> specs,Long ruleId,BigDecimal packaging,
                           Map<String,BigDecimal> profits,BigDecimal factor){
        public Template(String name,String specification,Packing packing,List<Spec> specs,Long ruleId,BigDecimal packaging){
            this(name,specification,packing,specs,ruleId,packaging,null,null);
        }
        public Template(String name,String specification,Packing packing,List<Spec> specs){this(name,specification,packing,specs,null,null);}
    }
    private static final ObjectMapper JSON=new ObjectMapper();
    private static String encode(Object value){
        try{return JSON.writeValueAsString(value);}
        catch(java.io.IOException e){throw new IllegalArgumentException("无法保存包装资料",e);}
    }
    static <T> T decode(String value,Class<T> type){
        try{return value==null?null:JSON.readValue(value,type);}
        catch(java.io.IOException e){throw new IllegalStateException("包装资料读取异常",e);}
    }
    private static Packing validate(Packing p){
        if(p==null)return null;
        String unit=clean(p.unit(),32),piece=clean(p.pieceUnit(),16);
        if((p.pieces()==null)!=piece.isEmpty()||p.pieces()!=null&&(unit.isEmpty()||p.pieces()<1||p.pieces()>1000000))
            throw new IllegalArgumentException("请同时填写采购单位、内含单位及每份数量（1 至 1000000）");
        for(var n:Arrays.asList(p.lengthCm(),p.widthCm(),p.heightCm(),p.weightG()))
            if(n!=null&&(unit.isEmpty()||n.signum()<=0||n.compareTo(BigDecimal.valueOf(1000000))>0||n.stripTrailingZeros().scale()>3))
                throw new IllegalArgumentException("填写尺寸或重量时需要采购单位，数值须大于零且不超过 1000000，最多三位小数");
        return new Packing(unit,piece,p.pieces(),p.lengthCm(),p.widthCm(),p.heightCm(),p.weightG());
    }

    @GetMapping("/templates")
    public ApiResponse<List<Map<String,Object>>> templates(@RequestParam long categoryId,@AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"selection.view");
        return ApiResponse.ok(db.query("""
            SELECT id,payload FROM selection_templates WHERE category_id=? AND archived_by IS NULL ORDER BY name
            """,(rs,n)->Map.<String,Object>of("id",rs.getLong(1),"data",decode(rs.getString(2),Template.class)),categoryId));
    }

    @PostMapping("/templates") @Transactional
    public ApiResponse<Long> template(@RequestParam long categoryId,@RequestBody Template input,@AuthenticationPrincipal AuthUser user){
        edit(user);
        auth.requirePermission(user.id(),"selection.templates.manage");
        String name=clean(input.name(),60),spec=clean(input.specification(),255);
        Packing p=validate(input.packing());
        if(name.isEmpty()||spec.isEmpty()||p==null||p.unit().isEmpty())
            throw new IllegalArgumentException("模板需要名称、采购规格和采购单位");
        validateSpecs(input.specs(),true);
        if(input.profits()!=null||input.factor()!=null){
            if(input.ruleId()==null)throw new IllegalArgumentException("请选择定价公式");
            SelectionFlowController.validatePricing(input.specs(),input.profits(),input.factor());
        }
        if(input.ruleId()!=null){
            auth.requirePermission(user.id(),"pricing.quote");
            SelectionFlowController.rule(db,input.ruleId());
        }
        if(db.queryForList("SELECT id FROM goods_categories WHERE id=? AND enabled=TRUE FOR UPDATE",categoryId).isEmpty())
            throw new IllegalArgumentException("请选择启用品类");
        if(!db.queryForList("SELECT id FROM selection_templates WHERE category_id=? AND active_name=?",categoryId,name).isEmpty())
            throw new IllegalArgumentException("同品类已有同名模板，请更换名称或停用旧模板");
        db.update("INSERT INTO selection_templates(category_id,name,payload,created_by) VALUES (?,?,?,?)",
                categoryId,name,encode(new Template(name,spec,p,input.specs(),input.ruleId(),input.packaging(),input.profits(),input.factor())),user.id());
        return ApiResponse.ok(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
    }

    @PostMapping("/templates/{id}/bind-price") @Transactional
    public ApiResponse<Long> bindPrice(@PathVariable long id,@RequestBody SelectionFlowController.Plan plan,@AuthenticationPrincipal AuthUser user){
        edit(user);
        auth.requirePermission(user.id(),"selection.templates.manage");
        auth.requirePermission(user.id(),"pricing.quote");
        var rows=db.queryForList("SELECT CAST(payload AS CHAR CHARACTER SET utf8mb4) FROM selection_templates WHERE id=? AND archived_by IS NULL FOR UPDATE",String.class,id);
        if(rows.isEmpty())throw new IllegalArgumentException("规格模板已停用或不存在");
        var t=decode(rows.get(0),Template.class);
        SelectionFlowController.compute(db,new SelectionFlowController.Estimate(null,null,t.specs(),plan));
        db.update("UPDATE selection_templates SET payload=? WHERE id=?",encode(new Template(t.name(),t.specification(),t.packing(),t.specs(),plan.ruleId(),plan.packaging(),plan.profits(),plan.factor())),id);
        return ApiResponse.ok(id);
    }

    @PostMapping("/templates/{id}/archive")
    public ApiResponse<Long> archive(@PathVariable long id,@AuthenticationPrincipal AuthUser user){
        edit(user);
        auth.requirePermission(user.id(),"selection.templates.manage");
        if(db.update("UPDATE selection_templates SET archived_by=? WHERE id=? AND archived_by IS NULL",user.id(),id)!=1)
            throw new IllegalArgumentException("模板已停用或不存在");
        return ApiResponse.ok(id);
    }

    @GetMapping("/{id}") @Transactional(readOnly=true)
    public ApiResponse<Map<String,Object>> details(@PathVariable long id,@AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"selection.view");
        var result=db.queryForMap("SELECT revision,image_stage imageStage,image_folder imageFolder,CAST(packing AS CHAR CHARACTER SET utf8mb4) packing FROM selection_candidates WHERE id=?",id);
        result.put("packing",decode((String)result.get("packing"),Packing.class));
        result.put("sources",db.queryForList("""
            SELECT c.id,CONCAT('XP-',LPAD(c.id,GREATEST(6,LENGTH(c.id)),'0')) code,c.source_url url,
                   c.purchase_price price,c.specification,c.title,c.updated_at approvedAt,IF(?,s.supplier_name,NULL) supplierName
            FROM selection_candidates anchor JOIN selection_candidates c ON c.goods_id=anchor.goods_id
            LEFT JOIN source_suppliers ss ON ss.candidate_id=c.id LEFT JOIN suppliers s ON s.id=ss.supplier_id
            WHERE anchor.id=? AND c.status='APPROVED' ORDER BY c.updated_at DESC,c.id DESC
            """,auth.hasPermission(user.id(),"warehouse.goods.purchase"),id));
        if(auth.hasPermission(user.id(),"master.goods.view"))
            result.put("goods",db.queryForList("""
                SELECT g.id,g.goods_code goodsCode,g.goods_name goodsName,g.unit
                FROM selection_candidates c JOIN warehouse_goods g ON g.id=c.goods_id
                WHERE c.id=? AND g.status='ACTIVE' AND g.is_deleted=FALSE
                  AND NOT EXISTS (SELECT 1 FROM goods_retirements r WHERE r.live_goods=g.id)
                """,id).stream().findFirst().orElse(null));
        result.put("reviews",db.queryForList("""
            SELECT r.decision,r.reason,u.display_name reviewer,r.reviewed_at reviewedAt
            FROM selection_reviews r JOIN users u ON u.id=r.reviewer_id
            WHERE r.candidate_id=? ORDER BY r.revision DESC
            """,id));
        if(auth.hasPermission(user.id(),"selection.approve")&&auth.hasPermission(user.id(),"warehouse.locations.view"))
            result.put("warehouses",db.queryForList("SELECT id,warehouse_name name FROM warehouses WHERE status='ACTIVE' ORDER BY is_default DESC,id"));
        result.put("specs",db.queryForList("""
            SELECT s.suffix,s.units,s.length_cm lengthCm,s.width_cm widthCm,s.height_cm heightCm,s.weight_kg weightKg,ROUND(s.units*c.purchase_price,4) cost
            FROM selection_specs s JOIN selection_candidates c ON c.id=s.candidate_id
            WHERE s.candidate_id=? ORDER BY s.position_no
            """,id));
        if(auth.hasPermission(user.id(),"master.shops.view")){
            result.put("options",db.queryForList("""
                SELECT s.id,s.shop_name name,p.prefix,IF(s.status='ACTIVE' AND s.is_deleted=FALSE,1,0) enabled
                FROM shops s LEFT JOIN shop_sku_prefixes p ON p.shop_id=s.id
                WHERE (s.status='ACTIVE' AND s.is_deleted=FALSE) OR EXISTS(
                  SELECT 1 FROM selection_shops a WHERE a.shop_id=s.id AND a.candidate_id=?)
                ORDER BY s.shop_name,s.id
                """,id));
            result.put("shops",db.queryForList("SELECT shop_id FROM selection_shops WHERE candidate_id=?",Long.class,id));
        }
        if(auth.hasPermission(user.id(),"menu.images")){
            result.put("photos",db.queryForList("""
                SELECT a.id,a.source_type sourceType,a.external_url externalUrl,a.status,i.purpose
                FROM selection_images i JOIN image_assets a ON a.id=i.asset_id
                WHERE i.candidate_id=? ORDER BY i.position_no
                """,id));
        }
        if(auth.hasPermission(user.id(),"pricing.quote"))result.put("snapshot",SelectionFlowController.snapshot(db,id));
        if(auth.hasPermission(user.id(),"master.shops.view"))
            result.put("tasks",db.queryForList("SELECT t.id,s.shop_name shopName,t.draft_id draftId,t.completed_at completedAt FROM selection_draft_tasks t JOIN shops s ON s.id=t.shop_id WHERE t.candidate_id=?",id));
        return ApiResponse.ok(result);
    }

    private static void validateSpecs(List<Spec> specs,boolean submit){
        if(specs==null)throw new IllegalArgumentException("请刷新选品中心后重新编辑");
        if(specs.size()>100||submit&&specs.isEmpty())throw new IllegalArgumentException("候选规格最多 100 个，提审至少需要一个");
        Set<String> suffixes=new HashSet<>();
        for(Spec spec:specs){
            if(spec==null||!clean(spec.suffix(),32).matches("[A-Za-z0-9]{1,32}")||spec.units()==null||
               spec.units().signum()<=0||spec.units().scale()>4||spec.units().compareTo(BigDecimal.TEN.pow(14))>=0)
                throw new IllegalArgumentException("规格后缀限英文字母和数字，消耗数量须为正数且最多四位小数");
            var kg=spec.weightKg();
            if(kg!=null&&(kg.signum()<=0||kg.stripTrailingZeros().scale()>4||kg.compareTo(BigDecimal.TEN.pow(8))>=0))
                throw new IllegalArgumentException("每个销售规格的重量须大于零，单位 kg，最多四位小数");
            for(var size:Arrays.asList(spec.lengthCm(),spec.widthCm(),spec.heightCm()))
                if(size!=null&&(size.signum()<=0||size.scale()>3||size.compareTo(BigDecimal.valueOf(1000000))>0))
                    throw new IllegalArgumentException("销售规格尺寸须为正数，最多三位小数，不超过 1000000 cm");
            if(!suffixes.add(spec.suffix().trim().toUpperCase(Locale.ROOT)))throw new IllegalArgumentException("候选规格后缀重复");
        }
    }
    private void detailsForSave(long id,Draft d,AuthUser user,boolean submit){
        validateSpecs(d.specs(),submit);
        if(d.shops()!=null||submit){
            auth.requirePermission(user.id(),"master.shops.view");
            if(d.shops()==null||submit&&d.shops().isEmpty()||d.shops().stream().anyMatch(Objects::isNull)||new HashSet<>(d.shops()).size()!=d.shops().size())
                throw new IllegalArgumentException("提审请选择目标店铺，店铺不能重复");
            for(Long shop:new TreeSet<>(d.shops()))
                if(db.queryForList("SELECT id FROM shops WHERE id=? AND status='ACTIVE' AND is_deleted=FALSE FOR UPDATE",shop).isEmpty())
                    throw new IllegalArgumentException("目标店铺已停用，请移除后重试");
        }
        if(d.photos()!=null){
            auth.requirePermission(user.id(),"menu.images");
            if(d.photos().size()>20)throw new IllegalArgumentException("每款最多关联 20 张图片");
            Set<Photo> seen=new HashSet<>();
            for(Photo photo:d.photos()){
                if(photo==null||photo.id()==null||!Set.of("REFERENCE","FINAL").contains(Objects.toString(photo.purpose(),""))||!seen.add(photo))
                    throw new IllegalArgumentException("图片用途无效或同组图片重复");
                if(db.queryForList("SELECT id FROM image_assets WHERE id=? AND status='ACTIVE' FOR UPDATE",photo.id()).isEmpty())
                    throw new IllegalArgumentException("图片已停用，请移除后重试");
            }
        }else if(submit&&!db.queryForList("SELECT asset_id FROM selection_images WHERE candidate_id=?",id).isEmpty())
            throw new IllegalArgumentException("请使用具有图片库权限的账号核对素材后提审");
        db.update("DELETE FROM selection_specs WHERE candidate_id=?",id);
        int pos=0;
        for(Spec spec:d.specs())db.update("INSERT INTO selection_specs(candidate_id,position_no,suffix,units,length_cm,width_cm,height_cm,weight_kg) VALUES(?,?,?,?,?,?,?,?)",
                id,pos++,spec.suffix().trim(),spec.units(),spec.lengthCm(),spec.widthCm(),spec.heightCm(),spec.weightKg());
        if(d.shops()!=null){
            db.update("DELETE FROM selection_shops WHERE candidate_id=?",id);
            for(Long shop:d.shops())db.update("INSERT INTO selection_shops(candidate_id,shop_id) VALUES(?,?)",id,shop);
        }
        if(d.photos()!=null){
            db.update("DELETE FROM selection_images WHERE candidate_id=?",id);
            pos=0;
            for(Photo photo:d.photos())db.update("INSERT INTO selection_images(candidate_id,asset_id,purpose,position_no) VALUES(?,?,?,?)",id,photo.id(),photo.purpose(),pos++);
        }
    }
    private static String clean(String s,int max){
        String value=Objects.toString(s,"").trim();
        if(value.length()>max)throw new IllegalArgumentException("字段超长，请缩短后保存");
        return value;
    }
    @PostMapping("/{id}") @Transactional
    public ApiResponse<Map<String,Object>> save(@PathVariable long id,@RequestBody Draft d,@AuthenticationPrincipal AuthUser user){
        edit(user);
        String action=Objects.toString(d.action(),"");
        if(!Set.of("SAVE","SUBMIT","WITHDRAW").contains(action))throw new IllegalArgumentException("操作无效");
        int changed;
        if(action.equals("WITHDRAW")){
            changed=db.update("UPDATE selection_candidates SET status='DRAFT',image_stage=NULL,image_folder=NULL,revision=revision+1,updated_by=? WHERE id=? AND revision=? AND status='READY'",user.id(),id,d.revision());
        }else{
            String title=clean(d.title(),300),en=clean(d.englishTitle(),500),spec=clean(d.specification(),300),notes=clean(d.notes(),1000);
            boolean submit=action.equals("SUBMIT");
            if(d.price()!=null&&(d.price().signum()<0||d.price().scale()>4||d.price().compareTo(BigDecimal.TEN.pow(12))>=0))
                throw new IllegalArgumentException("采购价应为非负数，最多四位小数");
            if(submit&&(title.length()>255||spec.length()>255))throw new IllegalArgumentException("建档要求中文标题与采购规格各不超过 255 字");
            if(submit&&(title.isEmpty()||en.isEmpty()||spec.isEmpty()||d.categoryId()==null||d.price()==null||d.price().signum()==0))
                throw new IllegalArgumentException("提交前请填写品类、中英文标题、采购规格和大于零的采购价");
            if(d.categoryId()!=null&&db.queryForList("SELECT id FROM goods_categories WHERE id=? AND enabled=TRUE FOR UPDATE",d.categoryId()).isEmpty())
                throw new IllegalArgumentException("请选择启用品类");
            if(db.queryForList("SELECT id FROM selection_candidates WHERE id=? AND revision=? AND status='DRAFT' FOR UPDATE",id,d.revision()).isEmpty())
                throw new IllegalArgumentException("记录已变化，请刷新后重试");
            Packing packing=validate(d.packing());
            if(packing!=null)db.update("UPDATE selection_candidates SET packing=? WHERE id=?",encode(packing),id);
            detailsForSave(id,d,user,submit);
            if(submit&&d.plan()==null)throw new IllegalArgumentException("提交前请选择定价模板并核对各店铺价格");
            if(d.plan()==null&&!auth.hasPermission(user.id(),"pricing.quote")&&!db.queryForList("SELECT id FROM selection_candidates WHERE id=? AND price_snapshot IS NOT NULL",id).isEmpty())
                throw new IllegalArgumentException("该草稿已有店铺定价，需要定价权限才能修改");
            String snapshot=null;
            if(d.plan()!=null){
                auth.requirePermission(user.id(),"pricing.quote");
                var quote=SelectionFlowController.compute(db,new SelectionFlowController.Estimate(d.price(),d.shops(),d.specs(),d.plan()));
                if(submit&&quote.lines().isEmpty())throw new IllegalArgumentException("请先完成店铺定价");
                snapshot=encode(quote);
            }
            db.update("UPDATE selection_candidates SET price_snapshot=?,image_stage=?,image_folder=NULL,image_operator=NULL,image_updated_at=NULL WHERE id=?",
                snapshot,submit?"PENDING":null,id);
            changed=db.update("""
                UPDATE selection_candidates SET title=?,english_title=?,category_id=?,specification=?,purchase_price=?,notes=?,
                  status=?,updated_by=?,revision=revision+1 WHERE id=? AND revision=? AND status='DRAFT'
                """,title,en,d.categoryId(),spec,d.price(),notes,submit?"READY":"DRAFT",user.id(),id,d.revision());
        }
        if(changed!=1)throw new IllegalArgumentException("记录已更新或状态已变化，请刷新后重试");
        return ApiResponse.ok(Map.of("id",id));
    }
}
