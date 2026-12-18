package com.lue.erp.masterdata;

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
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="1") int page,
            @AuthenticationPrincipal AuthUser user){
        auth.requirePermission(user.id(),"selection.view");
        if(page<1||q.length()>300||!Set.of("","DRAFT","READY").contains(status))throw new IllegalArgumentException("查询条件无效");
        String from=" FROM selection_candidates c JOIN users u ON u.id=c.owner_id LEFT JOIN goods_categories g ON g.id=c.category_id "+
            "WHERE (?='' OR c.status=?) AND LOCATE(?,CONCAT_WS(' ', "+XP+",c.title,c.english_title,c.specification,c.source_url,c.source_key,g.name,u.display_name))>0";
        long total=db.queryForObject("SELECT COUNT(*)"+from,Long.class,status,status,q.trim());
        var items=db.queryForList("SELECT "+XP+" code,c.id,c.title,c.english_title englishTitle,c.source_url url,c.source_key sourceKey,"+
            "c.category_id categoryId,g.name category,c.specification,c.purchase_price price,c.notes,c.status,c.revision,u.display_name owner,c.updated_at updatedAt"+
            from+" ORDER BY c.id DESC LIMIT 30 OFFSET ?",status,status,q.trim(),(page-1L)*30);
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

    public record Draft(long revision,String title,String englishTitle,Long categoryId,String specification,BigDecimal price,String notes,String action){}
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
            changed=db.update("UPDATE selection_candidates SET status='DRAFT',revision=revision+1,updated_by=? WHERE id=? AND revision=? AND status='READY'",user.id(),id,d.revision());
        }else{
            String title=clean(d.title(),300),en=clean(d.englishTitle(),500),spec=clean(d.specification(),300),notes=clean(d.notes(),1000);
            boolean submit=action.equals("SUBMIT");
            if(d.price()!=null&&(d.price().signum()<0||d.price().scale()>4||d.price().compareTo(BigDecimal.TEN.pow(12))>=0))
                throw new IllegalArgumentException("采购价应为非负数，最多四位小数");
            if(submit&&(title.isEmpty()||en.isEmpty()||spec.isEmpty()||d.categoryId()==null||d.price()==null||d.price().signum()==0))
                throw new IllegalArgumentException("提交前请填写品类、中英文标题、采购规格和大于零的采购价");
            if(d.categoryId()!=null&&db.queryForList("SELECT id FROM goods_categories WHERE id=? AND enabled=TRUE FOR UPDATE",d.categoryId()).isEmpty())
                throw new IllegalArgumentException("请选择启用品类");
            changed=db.update("""
                UPDATE selection_candidates SET title=?,english_title=?,category_id=?,specification=?,purchase_price=?,notes=?,
                  status=?,updated_by=?,revision=revision+1 WHERE id=? AND revision=? AND status='DRAFT'
                """,title,en,d.categoryId(),spec,d.price(),notes,submit?"READY":"DRAFT",user.id(),id,d.revision());
        }
        if(changed!=1)throw new IllegalArgumentException("记录已更新或状态已变化，请刷新后重试");
        return ApiResponse.ok(Map.of("id",id));
    }
}
