package boxcrew;

import java.nio.file.*;
import java.util.*;
import java.net.*;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.*;
import net.minecraft.server.packs.repository.*;
import net.minecraft.server.packs.resources.*;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.profiling.InactiveProfiler;

import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;

public final class Checks {
    static int count;
    static void ok(boolean cond,String msg){if(!cond)throw new AssertionError(msg);count++;}
    static void reject(Runnable r){try{r.run();}catch(RuntimeException ex){count++;return;}throw new AssertionError("Request should be rejected");}
    static final String piston="minecraft:piston",wood="minecraft:oak_log",planks="minecraft:oak_planks",stone="minecraft:cobblestone";
    static final class Recipes extends RecipeManager {
        Recipes(net.minecraft.core.HolderLookup.Provider access,ResourceManager rm){
            super(access);
            var p=InactiveProfiler.INSTANCE;
            apply(prepare(rm,p),rm,p);
            finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);
        }
    }
    static void testPlanner(Planner.Book book, Recipes rm){
        var plan=new Planner(book,Catalog::limit);
        var raw=Map.of(wood,3,stone,16,"minecraft:redstone",4,"minecraft:iron_ingot",4);
        var b=plan.next(Map.of(piston,4),raw,27,true);
        ok(b.cargo.equals(Map.of(piston,4))&&b.take.equals(raw),"pistons "+b.cargo+" raw "+b.take);
        ok(b.steps.size()==2&&b.surplus.isEmpty(),"piston chain");
        for(var step:b.steps){
            var grid=CraftingInput.of(3,3,step.grid().stream().map(id->id.isBlank()?ItemStack.EMPTY:new ItemStack(Catalog.item(id))).toList());
            var recipe=rm.getRecipes().stream().map(RecipeHolder::value).filter(r->r instanceof ShapedRecipe||r instanceof ShapelessRecipe)
                .map(r->(CraftingRecipe)r).filter(r->r.matches(grid,null)).findFirst().orElseThrow();
            var out=recipe.assemble(grid);
            ok(Catalog.id(out).equals(step.rule().output())&&out.getCount()==step.rule().count(),"server verification");
        }
        var demoStock=Map.of(wood,5,stone,16,"minecraft:redstone",4,"minecraft:iron_ingot",4);
        var demo=plan.next(new TreeMap<>(Map.of(piston,4,planks,5)),demoStock,27,true);
        ok(demo.cargo.equals(Map.of(planks,5,piston,4))&&demo.slots==2,"demo order");
        ok(demo.take.equals(demoStock)&&demo.surplus.equals(Map.of(planks,3)),"demo conservation");
        var partial=plan.next(Map.of(piston,12),raw,27,true);
        ok(partial.cargo.get(piston)==4,"partial "+partial.cargo);
        ok(MenuRun.validHand(ItemStack.EMPTY),"empty hand can recover shulkers");
        ok(MenuRun.validHand(new ItemStack(Items.IRON_PICKAXE)),"tool remains optional");
        ok(!MenuRun.validHand(new ItemStack(Items.IRON_SWORD)),"unrelated item left alone");
        var grouped=new LinkedHashMap<String,Integer>();
        grouped.put(stone,20*64);grouped.put(wood,10*64);grouped.put(piston,7*64);
        var packed=plan.next(grouped,grouped,27,true);
        ok(packed.cargo.equals(Map.of(stone,1280,piston,448))&&packed.slots==27,"skip 10-slot lot, fill 7-slot gap");
        ok(!packed.take.containsKey(wood),"deferred type stays in warehouse");
        var types=Split.parts(grouped,6);
        for(var e:grouped.entrySet())ok(types.stream().filter(p->p.containsKey(e.getKey())).count()==1,"one worker per lot");
        var large=new LinkedHashMap<String,Integer>();
        large.put(stone,27*64*5+67);
        var lots6=Split.parts(large,6);
        ok(lots6.stream().filter(p->p.get(stone)==1728).count()==5&&lots6.getLast().get(stone)==67,"five full boxes, one tail");
        var loose=new LinkedHashMap<String,Integer>();
        loose.put("minecraft:water_bucket",23);loose.put("minecraft:oak_sign",64);loose.put(stone,3);
        var singletons=plan.next(loose,loose,27,false);
        ok(singletons.slots==27&&singletons.cargo.size()==2&&singletons.cargo.get("minecraft:oak_sign")==64,"1/16 stack limits");
        loose.put("minecraft:water_bucket",26);
        ok(plan.next(loose,loose,27,true).cargo.equals(Map.of("minecraft:water_bucket",26,stone,3)),"partial stack fits last slot");
        for(int workers:new int[]{1,2,6,8,32}){
            var slices=Split.distribute(grouped,workers);
            for(int i=0;i<workers;i++){
                var part=Settings.share(grouped,(i+1)+"/"+workers);
                for(var e:part.entrySet())ok(grouped.get(e.getKey()).equals(e.getValue()),"whole type in static split");
            }
            ok(slices.stream().mapToInt(Map::size).sum()==3,"no duplicate shards");
        }
        var reserve=new LinkedHashMap<String,Integer>();
        reserve.put("minecraft:stick",4);reserve.put(planks,2);
        var direct=plan.next(reserve,Map.of(planks,2),27,true);
        ok(direct.take.equals(Map.of(planks,2))&&direct.cargo.equals(Map.of(planks,2)),"reserved");
        var mult=plan.next(Map.of(stone,4000),Map.of(stone,4000),27,true);
        ok(mult.cargo.get(stone)==27*64&&mult.slots==27,"multi-trip");
        ok(plan.next(Map.of("minecraft:iron_block",1),Map.of(),27,true).cargo.isEmpty(),"compression cycle");
        var loops=plan.next(Map.of("minecraft:iron_bars",160),Map.of("minecraft:iron_ingot",9),27,true);
        ok(loops.cargo.get("minecraft:iron_bars")==16,"partially stocked cycle");
        ok(plan.next(Map.of(piston,1),raw,27,false).cargo.isEmpty(),"no craft");
        ok(plan.next(Map.of("minecraft:shulker_box",1),Map.of("minecraft:shulker_box",1),27,true).cargo.isEmpty(),"no nesting");
        var extra=plan.next(Map.of(planks,5),Map.of(wood,2),27,true);
        ok(extra.surplus.equals(Map.of(planks,3)),"surplus");
        ok(Catalog.emptyBox(new ItemStack(Items.SHULKER_BOX)),"empty shell");
        ok(!Catalog.emptyBox(new ItemStack(Items.STONE)),"solid item");
        for(int n=1;n<=8;n++){
            var required=new LinkedHashMap<>(Map.of(stone,6381,piston,13,"minecraft:shulker_box",5));
            var split=Split.parts(required,n);
            var sum=new HashMap<String,Integer>();
            for(var part:split)part.forEach((id,amount)->Planner.add(sum,id,amount));
            ok(split.size()==n&&sum.equals(required),"no duplicate items with "+n+" workers");
        }
        var scope=new Fleet.Scope("0 0 0 0","8 64 8","12 64 8","7 64 6",true,false,"overworld");
        scope.validate();
        var bounded=new Order(scope.area(),scope.table(),scope.dest(),List.of(),true,false,Map.of(stone,4));
        ok(scope.accepts(bounded,"overworld"),"opt in");
        ok(!scope.accepts(bounded,"nether"),"dimension");
        ok(!scope.accepts(new Order(scope.area(),scope.table(),"",List.of(),true,false,bounded.demand()),"overworld"),"recipient");
        ok(!scope.accepts(new Order(scope.area(),scope.table(),scope.dest(),List.of(),true,true,bounded.demand()),"overworld"),"machines");
        var defaults=Provider.Config.defaults();
        var id=UUID.fromString("36c1ce19-32aa-42bd-93c5-791dd9f5d430");
        ok(Travel.command(id,new net.minecraft.core.BlockPos(-43,64,12)).equals(
            "teleport "+id+" -42.5 64 12.5"),"only a UUID and centered coordinates");
        ok(!defaults.teleport(),"no default teleport");
        var old=BoxCrew.JSON.toJsonTree(defaults).getAsJsonObject();
        old.remove("teleport");
        ok(!defaults.update(old).teleport(),"upgrade does not enable teleport");
        old.addProperty("teleport",true);
        ok(defaults.update(old).teleport(),"administrator can enable teleport");
        old.addProperty("teleport",false);
        ok(!defaults.update(old).teleport(),"administrator can require walking");
        reject(()->Split.parts(Map.of(stone,1),0));
        reject(()->Split.parts(Map.of(stone,1),9));
        var single=Split.parts(Map.of("minecraft:shulker_box",1),2);
        ok(single.get(0).size()==1&&single.get(1).isEmpty(),"single shell only");
        for(int i=1;i<=8;i++){
            var table=new LinkedHashMap<String,Integer>();
            table.put(stone,10000000);table.put(piston,1783);
            var lots=Split.parts(table,i);
            ok(lots.stream().mapToInt(l->l.getOrDefault(stone,0)).sum()==10000000,"large distribution");
        }
    }
    static void accessChecks()throws Exception {
        var dir=Files.createTempDirectory("boxcrew-test-");
        var file=dir.resolve("boxcrew-access.json");
        UUID id=UUID.randomUUID();
        String key=id.toString();
        try{
            var entries=Access.read(file);
            ok(entries.isEmpty(),"no default grants");
            entries.put(id,new Access.Entry(id,"LabUser",Access.Mode.STORAGE));
            Access.save(file,entries);
            ok(Access.read(file).equals(entries),"persistent grant");
            ok(Access.permits(Access.Mode.STORAGE,false),"ordinary storage");
            ok(!Access.permits(Access.Mode.STORAGE,true),"ordinary cannot inspect machines");
            ok(Access.permits(Access.Mode.MACHINES,true)&&Access.permits(Access.Mode.MACHINES,false),"machines");
            ok(!Access.permits(Access.Mode.DENY,true)&&!Access.permits(Access.Mode.DENY,false),"deny");
            entries.put(id,new Access.Entry(id,"Renamed",Access.Mode.DENY));
            Access.save(file,entries);
            ok(Access.read(file).get(id).mode()==Access.Mode.DENY,"persistent revoke");
            ok(Access.read(file).size()==1,"name change keeps UUID");
            entries.clear();Access.save(file,entries);
            ok(Access.read(file).isEmpty(),"reset");
            for(var bad:List.of("null","{}","[null]","[{}]","[{\"mode\":\"unknown\"}]","[]bad")){
                Files.writeString(file,bad);
                reject(()->Access.read(file));
            }
            var a=new Access.Entry(id,"LabUser",Access.Mode.MACHINES);
            Files.writeString(file,BoxCrew.JSON.toJson(List.of(a,a)));
            reject(()->Access.read(file));
            var g=new Access.Grant(key,"minecraft:overworld","0 0 0 0","8 64 8","12 64 8",List.of("A","B"),false);
            var order=new Order("0 0 0 0","8 64 8","12 64 8",List.of("B"),true,false,Map.of(stone,1));
            ok(g.matches(id,"minecraft:overworld",order),"legacy grant with fewer workers");
            ok(!g.matches(UUID.randomUUID(),"minecraft:overworld",order),"other user");
            ok(!g.matches(id,"minecraft:the_nether",order),"other dimension");
            for(var o:List.of(
                new Order("0 0 1 0","8 64 8","12 64 8",List.of("B"),true,false,Map.of(stone,1)),
                new Order("0 0 0 0","8 64 8","",List.of("B"),true,false,Map.of(stone,1)),
                new Order("0 0 0 0","8 64 7","12 64 8",List.of("B"),true,false,Map.of(stone,1)),
                new Order("0 0 0 0","8 64 8","12 64 8",List.of("C"),true,false,Map.of(stone,1)),
                new Order("0 0 0 0","8 64 8","12 64 8",List.of("B"),true,true,Map.of(stone,1)))){
                ok(!g.matches(id,"minecraft:overworld",o),"legacy limits");
            }
        }finally{Files.deleteIfExists(file);Files.deleteIfExists(dir);}
    }
    static String mock(String api,String key,Map<String,Integer> list,boxcrew.mcp.ModelTools mcp){
        var cfg=new Provider.Config(api.replace("/chat/completions",""),"mock",key,2,true,false,false);
        var out=new Provider.Output(){public void step(String s){}public void delta(String s){}};
        var messages=new ArrayList<Object>();messages.add(Map.of("role","user","content",BoxCrew.JSON.toJson(list)));
        return Provider.run(cfg,messages,mcp==null?null:new Provider.Tools(){
            public List<Object> functions(){return mcp.functions();}
            public void append(com.google.gson.JsonArray requests,List<Object> history){mcp.append(requests,history);}
        },new Provider.Stop(),out);
    }
    static void providerChecks() throws Exception {
        var mockKey=UUID.randomUUID().toString();
        var cfg=new Provider.Config("https://example.org/v1","box-1",mockKey,2,true,true,false);
        var data=BoxCrew.JSON.toJsonTree(cfg.visible()).getAsJsonObject();
        ok(!data.has("key")&&!data.toString().contains(mockKey)&&!cfg.toString().contains(mockKey),"provider key is write-only");
        data.addProperty("base","https://example.org/v1/chat/completions");
        ok(cfg.update(data).equals(cfg),"same API keeps saved key");
        data.addProperty("clear",true);
        ok(!cfg.update(data).ready(),"explicit key removal");
        data.remove("clear");
        data.addProperty("base","https://other.example.org/v1");
        ok(cfg.update(data).key().isEmpty(),"different provider never inherits saved key");
        data.addProperty("base","http://127.0.0.1:8080/v1/models");
        ok(cfg.update(data).ready()&&cfg.update(data).base().equals("http://127.0.0.1:8080/v1"),"loopback list URL");
        data.addProperty("parallel",7);reject(()->cfg.update(data));data.addProperty("parallel",2);
        for(String bad:List.of("http://example.org/","https://a:b@example.org/v1","https://example.org/v1?q=1","https://example.org/v1/../v2")){
            data.addProperty("base",bad);reject(()->cfg.update(data));
        }
        var stream="""
            : heartbeat
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","function":{"name":"warehouse_","arguments":"{"}}]}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"state","arguments":"}"}}]}}]}

            data: [DONE]
            """;
        var answer=new StringBuilder();
        var out=new Provider.Output(){public void step(String s){} public void delta(String s){answer.append(s);}};
        var stop=new Provider.Stop();
        var result=Provider.stream(new java.io.ByteArrayInputStream(stream.getBytes(java.nio.charset.StandardCharsets.UTF_8)),stop,out);
        var f=result.getAsJsonArray("tool_calls").get(0).getAsJsonObject().getAsJsonObject("function");
        ok(f.get("name").getAsString().equals("warehouse_state")&&f.get("arguments").getAsString().equals("{}")&&answer.isEmpty(),"SSE tool fragments");
        try{Provider.stream(java.io.InputStream.nullInputStream(),stop,out);throw new AssertionError("incomplete SSE accepted");}
        catch(Provider.Problem expected){count++;}
        stop.stop();reject(stop::check);
    }
    static Map<String,String> translations(String language)throws Exception {
        var values=new HashMap<String,String>();
        try(var in=Checks.class.getResourceAsStream("/assets/boxcrew/lang/"+language+".json")){
            net.minecraft.locale.Language.loadFromJson(Objects.requireNonNull(in),values::put);
        }
        return values;
    }
    static void languages() throws Exception {
        var en=translations("en_us");var zh=translations("zh_cn");
        ok(en.keySet().equals(zh.keySet())&&en.size()>400,"language coverage");
        ok(en.values().stream().noneMatch(s->s.matches(".*[\\p{IsHan}].*")),"untranslated English");
        for(String key:en.keySet()){
            int args=zh.get(key).split("%s",-1).length-1;
            ok(!en.get(key).isBlank()&&en.get(key).split("%s",-1).length-1==args,"translation arguments "+key);
            String.format(Locale.ROOT,en.get(key),new Object[args]);
            if(key.startsWith("boxcrew.msg.")){
                String source=zh.get(key).replace("%s","42");
                var content=Lang.field(source).getContents();
                ok(content instanceof net.minecraft.network.chat.contents.TranslatableContents t&&t.getKey().equals(key),
                    "status match "+key+" — "+source+" => "+content);
            }
        }
        ok("make a bow".equals(Agent.mention("@BoT: make a bow")),"English chat");
        ok("status".equals(Agent.mention("@boxcrew status")),"full name");
        ok(Agent.mention("@bot123 hi")==null&&Agent.mention("@bot_name")==null,"do not capture player mentions");
        ok(Agent.localized(Agent.INTENT,"en_gb").contains("in English"),"English question");
        ok(Agent.localized(Agent.SCHEDULE,"zh_cn").contains("中文澄清"),"Chinese question");
        ok(Lang.prompt("保留我的自定义要求").equals("保留我的自定义要求")&&Lang.prompt("").isEmpty(),"custom prompt preserved");
        var raw="执行中 · Alex · 客户端 · 第 2 盒 · 取料 17 格\nminecraft:redstone 需 64 现有 12";
        ok(Lang.feedback(raw).getString().equals(raw),"wire fallback when no resources are loaded");
        ok(Lang.feedback("模型询问 · Alex · 任务完成").getString().equals("模型询问 · Alex · 任务完成"),"preserve question");
    }
    static void automation() throws Exception {
        ok(Agent.mention("hello @机器人")==null&&Agent.mention("/msg @机器人")==null,"ordinary chat");
        ok("做 500 个发射器".equals(Agent.mention(" @机器人：做 500 个发射器 ")),"private chat");
        ok("停止".equals(Agent.mention("＠机器人 停止")),"stop");
        var chat=new Order("0 0 0 0","1 0 1","2 0 2",List.of("A","B"),true,false,Map.of());
        var items=Map.of("minecraft:dispenser",500,"minecraft:hopper_minecart",300);
        var order=Agent.with(chat,chat.bots(),items);
        var instruction=BoxCrew.JSON.toJson(Map.of("items",items));
        var plan=BoxCrew.JSON.toJson(Map.of("workers",List.of("B","A"),"priority",List.of("minecraft:dispenser"),
            "craft",true,"assign",Map.of("minecraft:hopper_minecart","A","minecraft:dispenser","B")));
        ok(Agent.items(instruction).equals(items),"chat exact");
        for(var bad:List.of("0","-1","1.2","1e5","100000001","\"1\"","true","null"))reject(()->Agent.items("{\"items\":{\"minecraft:stone\":"+bad+"}}"));
        reject(()->Agent.items("{\"ask\":\"需要多少？\"}"));
        reject(()->Agent.items("{\"command\":\"op A\"}"));
        reject(()->Agent.with(chat,List.of(),Map.of("minecraft:air",1)).validate(false));
        reject(()->Agent.with(chat,List.of(),Map.of("minecraft:missing_item",1)).validate(false));
        reject(()->Agent.schedule(order,plan.replace("\"A\"","\"Z\"")));
        reject(()->Agent.schedule(order,plan.replace("assign","command")));
        reject(()->Agent.schedule(order,plan.replace("true","\"true\"")));
        reject(()->Agent.schedule(order,plan.replace("minecraft:hopper_minecart","minecraft:piston")));
        reject(()->Agent.verify(order,Agent.with(order,List.of("B"),Map.of("minecraft:dispenser",499)),true,false));
        reject(()->Agent.verify(order,Agent.with(order,List.of("C"),items),true,false));
        reject(()->Agent.verify(order,Agent.with(order,List.of(),items),true,false));
        reject(()->Agent.verify(order,new Order(order.area(),order.table(),"",order.bots(),true,false,items),true,false));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/v1/chat/completions",x->{
            try(x){
                var body=new String(x.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                boolean intent=requests.incrementAndGet()==1;
                String user=com.google.gson.JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
                if(intent==user.contains("minecraft:dispenser")){x.sendResponseHeaders(400,-1);return;}
                var payload=BoxCrew.JSON.toJson(Map.of("choices",List.of(Map.of("message",Map.of("content",intent?instruction:plan))))).getBytes();
                x.sendResponseHeaders(200,payload.length);x.getResponseBody().write(payload);
            }
        });
        server.start();
        try{
            var config=new Provider.Config("http://127.0.0.1:"+server.getAddress().getPort()+"/v1","mock","",2,false,false,false);
            var out=new Provider.Output(){public void step(String s){}public void delta(String s){}};
            for(boolean fromChat:new boolean[]{true,false}){
                var result=Agent.run(config,"发射器 500，漏斗矿车 300",fromChat?chat:order,fromChat,"zh_cn",o->{o.validate(true);return null;},new Provider.Stop(),out);
                Agent.verify(order,result.order(),true,false);
                var parts=Split.assigned(result.order(),result.assign());
                ok(parts.equals(List.of(Map.of("minecraft:dispenser",500),Map.of("minecraft:hopper_minecart",300))),"assignment preserves orders");
            }
            ok(requests.get()==3,"two-stage chat, one-stage projection");
        }finally{server.stop(0);}
        var grid=List.of(wood,"","","","","","","","");
        var step=new Planner.Step(new Planner.Rule(planks,4,List.of()),grid,10);
        ok(Planner.exactBatch(step,10,Map.of(wood,-9),Map.of(wood,1),40),"exact batch");
        ok(!Planner.exactBatch(step,10,Map.of(wood,-10),Map.of(wood,1),40),"surplus");
        ok(!Planner.exactBatch(step,10,Map.of(wood,-9),Map.of(wood,2),40),"split stacks");
        ok(!Planner.exactBatch(step,10,Map.of(wood,-9),Map.of(wood,1),39),"insufficient room");
        var bow=new Planner.Step(new Planner.Rule("minecraft:dispenser",1,List.of()),List.of("minecraft:bow","","","","","","","",""),2);
        ok(!Planner.exactBatch(bow,2,Map.of("minecraft:bow",-1),Map.of("minecraft:bow",1),20),"nonstackable");
    }
    static void api() throws Exception {
        providerChecks();
        var cfg=new Settings();cfg.bridge=true;cfg.bots="BC_01,BC_02";String testKey="session-only-test-value";
        var demand=Map.of(stone,200,piston,4);
        var json="{\"only\":[\"minecraft:piston\"],\"counts\":{\"minecraft:piston\":2},\"workers\":[\"BC_02\"]}";
        ok(!cfg.signature().contains(testKey),"secret on disk");
        for(int i=1;i<=32;i++){
            var total=new HashMap<String,Integer>();
            for(int k=1;k<=i;k++){
                var share=Settings.share(demand,k+"/"+i);
                share.forEach((id,n)->Planner.add(total,id,n));
            }
            ok(total.equals(demand),"client sharding "+i);
        }
        reject(()->Settings.share(demand,"0/3"));
        reject(()->Settings.share(demand,"9/3"));
        reject(()->Model.decide(cfg,demand,json.replace(":2}",":5}")));
        reject(()->Model.decide(cfg,demand,json.replace("BC_02","Unknown")));
        reject(()->Model.decide(cfg,demand,"{\"command\":\"test\"}"));
        reject(()->Model.endpoint("http://example.org/api"));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            try(exchange){
                String data=new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                if(!data.contains(piston)||data.contains(testKey)||!exchange.getRequestHeaders().getFirst("Authorization").equals("Bearer "+testKey)){
                    exchange.sendResponseHeaders(400,-1);return;
                }
                var body=BoxCrew.JSON.toJson(Map.of("choices",List.of(Map.of("message",Map.of("content",json))))).getBytes();
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try{
            String api="http://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions";
            var decision=Model.decide(cfg,demand,mock(api,testKey,demand,null));
            ok(decision.bots().equals(List.of("BC_02"))&&decision.demand().equals(Map.of(piston,2)),"local API");
            var wire=new BoxCrew.Message("run",decision);
            ok(BoxCrew.JSON.fromJson(BoxCrew.JSON.toJson(wire),BoxCrew.Message.class).equals(wire),"wire roundtrip");
        }finally{server.stop(0);}
    }
    static void mcp(Path mods) throws Exception {
        var cfg=new Settings();String testKey="only-for-loopback";
        var state=BoxCrew.JSON.toJson(Map.of("created",System.currentTimeMillis(),"materials",Map.of(piston,4),
            "lastClientScan",Map.of("stock",Map.of(stone,16),"time",0,"containers",1,"emptyBoxes",1)));
        var endpoint=new boxcrew.mcp.McpServer(mods,()->state,true);
        var client=new boxcrew.mcp.ModelTools(endpoint);
        ok(client.functions().size()==4,"all MCP tools");
        var basic=new boxcrew.mcp.ModelTools(new boxcrew.mcp.McpServer(mods,()->state,false));
        ok(basic.functions().size()==2,"code reading disabled");
        var method=Map.of("mod","malilib","className","fi.dy.masa.malilib.gui.GuiBase","method","initGui");
        java.util.function.BiFunction<String,Map<String,String>,com.google.gson.JsonArray> call=(name,args)->
            BoxCrew.JSON.toJsonTree(List.of(Map.of("id","c1","type","function","function",Map.of("name",name,
                "arguments",BoxCrew.JSON.toJson(args))))).getAsJsonArray();
        reject(()->basic.append(call.apply("read_method",method),new ArrayList<>()));
        reject(()->client.append(call.apply("run_command",Map.of()),new ArrayList<>()));
        var log=new ArrayList<Object>();
        client.append(call.apply("read_method",Map.of("mod","malilib","className","../boxcrew.json")),log);
        ok(log.getLast().toString().contains("Invalid arguments"),"reject file paths");
        log.clear();
        client.append(call.apply("read_method",method),log);
        ok(log.getLast().toString().contains("clearElements"),"real MaLiLib bytecode");
        ok(!cfg.signature().contains(testKey)&&!cfg.signature().contains("mcp"),"session-only MCP consent");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/v1/chat/completions",x->{
            try(x){
                String body=new String(x.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                int n=requests.incrementAndGet();
                if(!body.contains("tools")||body.contains(testKey)||(n==2&&!body.contains("minecraft:cobblestone=16"))||
                    (n==3&&!body.contains("clearElements"))){x.sendResponseHeaders(400,-1);return;}
                Object response=switch(n){
                    case 1-> Map.of("tool_calls",call.apply("warehouse_state",Map.of("section","lastClientScan")));
                    case 2-> Map.of("tool_calls",call.apply("read_method",method));
                    default-> Map.of("content","{}");
                };
                var payload=BoxCrew.JSON.toJson(Map.of("choices",List.of(Map.of("message",response)))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                x.sendResponseHeaders(200,payload.length);x.getResponseBody().write(payload);
            }
        });
        server.start();
        try{
            String api="http://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions";
            String result=mock(api,testKey,Map.of(piston,4),client);
            ok(result.equals("{}")&&requests.get()==3,"two MCP tool calls plus final model response");
        }finally{server.stop(0);}
    }
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();
        accessChecks();languages();
        if(args.length>0)mcp(Path.of(args[0]).getParent().resolve("mods"));
        ok(Panel.pack(Panel.unpack("-4 65 789",3)).equals("-4 65 789"),"coordinate roundtrip");
        ok(Panel.pack(new String[]{"","",""}).isBlank(),"optional coordinates");
        reject(()->Order.pos(Panel.pack(new String[]{"1","","3"})));
        var access=RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        try(var resources=new MultiPackResourceManager(PackType.SERVER_DATA,List.of(ServerPacksSource.createVanillaPackSource()))){
            for(var entry:TagLoader.loadTagsForExistingRegistries(resources,access))entry.apply();
            var lookup=net.minecraft.data.registries.VanillaRegistries.createLookup();
            for(var entry:BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(lookup))entry.apply();
            api();automation();
            var rm=new Recipes(lookup,resources);
            var book=Catalog.fromManager(rm,FeatureFlags.DEFAULT_FLAGS);
            System.out.println("Server craft outputs = "+book.size());
            testPlanner(book,rm);
            try(var fs=FileSystems.newFileSystem(Path.of(SharedConstants.class.getProtectionDomain().getCodeSource().getLocation().toURI()))){
                var local=Catalog.read(fs.getPath("/data/minecraft/recipe"));
                System.out.println("Local craft outputs = "+local.size());testPlanner(local,rm);
                int seconds=Integer.getInteger("boxcrew.stressSeconds",0);
                int bulk=Integer.getInteger("boxcrew.bulkOrders",0);
                CraftStress.run(rm,book,local,bulk==0?seconds:0);
                BulkOrders.run(rm,book,local,bulk,seconds);
            }
        }
        if(args.length>0&&Files.isDirectory(Path.of(args[0]))){
            int files=0,regions=0;
            try(var paths=Files.walk(Path.of(args[0]))){
                for(var f:paths.filter(p->p.toString().endsWith(".litematic")).toList()){
                    var root=NbtIo.readCompressed(f,NbtAccounter.create(512L<<20));
                    var areas=root.getCompoundOrEmpty("Regions");
                    ok(!areas.keySet().isEmpty(),"missing regions");
                    for(String name:areas.keySet()){
                        var region=areas.getCompoundOrEmpty(name);
                        ok(!region.getListOrEmpty("BlockStatePalette").isEmpty()&&region.getLongArray("BlockStates").isPresent(),"region");
                        regions++;
                    }
                    files++;
                }
            }
            System.out.println("Local Litematic NBT structure = "+files+" files / "+regions+" regions");
        }
        System.out.println("PASS "+count+" checks");
    }
}
