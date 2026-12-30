package boxcrew;

import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

final class Model {
    static final String SYSTEM="""
        你是 Minecraft 投影备料调度员。输入是指令、材料 ID 到需求量的表、允许的假人名和是否可合成。
        只返回一个 JSON 对象，无 Markdown。允许的字段如下。
        {"priority":["minecraft:piston"],"only":[],"exclude":[],"counts":{},"workers":[],"craft":true}
        priority 是优先备料顺序。only 非空时只取这些物品。exclude 排除这些物品。
        counts 可按用户要求减少某物品数量，不能超过清单。workers 是参与配送的假人按调度先后排列，
        空数组表示用全部，不能编造名字。craft 只在用户禁止合成时为 false。
        没有明确要求只取部分时必须保留完整清单。物品名使用提供的精确 ID。不要输出命令、解释或坐标。
        """;
    static URI endpoint(String raw){
        try{
            URI u=URI.create(raw.trim());
            String host=u.getHost();
            if(host!=null && u.getUserInfo()==null && u.getFragment()==null && u.getQuery()==null &&
                ("https".equalsIgnoreCase(u.getScheme()) || ("http".equalsIgnoreCase(u.getScheme())&&
                Set.of("localhost","127.0.0.1","[::1]").contains(host.toLowerCase(Locale.ROOT)))))return u;
        }catch(Exception ignored){}
        throw new IllegalArgumentException("使用完整 HTTPS 接口，或本机 HTTP 地址，不含查询参数");
    }
    static CompletableFuture<String> call(Settings cfg,Map<String,Integer> list){
        URI url=endpoint(cfg.api);
        if(cfg.model.isBlank())throw new IllegalArgumentException("请填写模型名");
        String key=cfg.key.trim();
        String prompt=BoxCrew.JSON.toJson(Map.of("instruction",cfg.prompt,"materials",list,"workers",cfg.workers(),"craft",cfg.craft));
        var body=BoxCrew.JSON.toJson(Map.of("model",cfg.model.trim(),"messages",List.of(
            Map.of("role","system","content",SYSTEM),Map.of("role","user","content",prompt))));
        var builder=HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(90))
            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if(!key.isBlank())builder.header("Authorization","Bearer "+key);
        var req=builder.build();
        return CompletableFuture.supplyAsync(()->{
            try(var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12)).build()){
                var res=http.send(req,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if(res.statusCode()!=200)throw new IllegalStateException("接口返回 HTTP "+res.statusCode());
                if(res.body().length()>1000000)throw new IllegalStateException("模型回复过长");
                return JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonArray("choices").get(0)
                    .getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
            }catch(IllegalStateException e){
                if(e.getMessage()!=null&&e.getMessage().startsWith("接口返回 HTTP "))throw e;
                throw new IllegalStateException("模型返回格式不符");
            }catch(Exception e){throw new IllegalStateException("模型连接或响应失败，检查地址、网络和接口格式");}
        });
    }
    static List<String> checked(JsonObject data,String key,Collection<String> allowed){
        if(!data.has(key))return List.of();
        var result=new LinkedHashSet<String>();
        for(var e:data.getAsJsonArray(key)){
            String s=e.getAsString();
            if(!allowed.contains(s))throw new IllegalArgumentException("模型选择了清单以外的对象");
            result.add(s);
        }
        return List.copyOf(result);
    }
    static Order decide(Settings cfg,Map<String,Integer> list,String raw){
        String json=raw.trim().replaceFirst("(?i)^\u0060\u0060\u0060(?:json)?","").replaceFirst("\u0060\u0060\u0060$","");
        JsonObject data=JsonParser.parseString(json).getAsJsonObject();
        if(!Set.of("priority","only","exclude","counts","workers","craft").containsAll(data.keySet()))
            throw new IllegalArgumentException("模型返回了未允许字段");
        var workers=checked(data,"workers",cfg.workers());
        if(workers.isEmpty())workers=cfg.workers();
        var only=checked(data,"only",list.keySet());
        var exclude=checked(data,"exclude",list.keySet());
        var sorted=new LinkedHashSet<>(checked(data,"priority",list.keySet()));
        sorted.addAll(list.keySet());
        var selected=new LinkedHashMap<String,Integer>();
        for(String id:sorted)if((only.isEmpty()||only.contains(id))&&!exclude.contains(id))selected.put(id,list.get(id));
        if(data.has("counts"))for(var e:data.getAsJsonObject("counts").entrySet()){
            int n=e.getValue().getAsBigDecimal().intValueExact();
            if(n<1||n>selected.getOrDefault(e.getKey(),0))throw new IllegalArgumentException("模型返回的数量越界");
            selected.put(e.getKey(),n);
        }
        if(selected.isEmpty())throw new IllegalArgumentException("任务清单为空");
        return cfg.order(selected,workers,!data.has("craft")||data.get("craft").getAsBoolean());
    }
}
