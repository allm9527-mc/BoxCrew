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
import net.minecraft.world.SimpleContainer;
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
        var reserve=new LinkedHashMap<String,Integer>();
        reserve.put("minecraft:stick",4);reserve.put(planks,2);
        var direct=plan.next(reserve,Map.of(planks,2),27,true);
        ok(direct.take.equals(Map.of(planks,2))&&direct.cargo.equals(Map.of(planks,2)),"reserved");
        var mult=plan.next(Map.of(stone,4000),Map.of(stone,4000),27,true);
        ok(mult.cargo.get(stone)==27*64&&mult.slots==27,"multi-trip");
        ok(plan.next(Map.of("minecraft:iron_block",1),Map.of(),27,true).cargo.isEmpty(),"compression cycle");
        var loops=plan.next(Map.of("minecraft:iron_bars",160),Map.of("minecraft:iron_ingot",9),27,true);
        ok(loops.cargo.get("minecraft:iron_bars")==16,"partially stocked cycle");
        ok(!Catalog.emptyBox(Catalog.pack(new ItemStack(Items.SHULKER_BOX),Map.of(stone,1))),"packed box is not empty");
        reject(()->Catalog.pack(new ItemStack(Items.SHULKER_BOX),Map.of(stone,27*64+1)));
        var exact=Catalog.pack(new ItemStack(Items.SHULKER_BOX),Map.of(stone,27*64));
        ok(exact.get(DataComponents.CONTAINER).nonEmptyItemCopyStream().count()==27,"all 27 slots");
        ok(plan.next(Map.of(piston,1),raw,27,false).cargo.isEmpty(),"no craft");
        ok(plan.next(Map.of("minecraft:shulker_box",1),Map.of("minecraft:shulker_box",1),27,true).cargo.isEmpty(),"no nesting");
        var extra=plan.next(Map.of(planks,5),Map.of(wood,2),27,true);
        ok(extra.surplus.equals(Map.of(planks,3)),"surplus");
        var source=new SimpleContainer(5);var bot=new SimpleContainer(1);
        source.setItem(0,new ItemStack(Items.BLUE_SHULKER_BOX));source.setItem(1,new ItemStack(Items.OAK_LOG,2));
        var wh=new Warehouse();wh.index(source,true);
        var carrier=new Warehouse.Cell(bot,0);
        var packed=wh.stage(extra,carrier);
        ok(!source.getItem(0).isEmpty()&&bot.isEmpty(),"staged only");
        wh.commit();
        ok(wh.stock.get(wood)==2&&!bot.isEmpty()&&packed.getItem()==Items.BLUE_SHULKER_BOX,"commit");
        ok(source.countItem(Items.OAK_PLANKS)==3&&source.countItem(Items.OAK_LOG)==0,"resource conservation");
        ok(packed.get(DataComponents.CONTAINER).copyOne().getCount()==5,"shulker contents");
        var target=new SimpleContainer(new ItemStack(Items.DIRT));
        ok(!Warehouse.deliver(carrier,packed,target,1)&&!bot.isEmpty(),"full destination");
        target.clearContent();
        ok(Warehouse.deliver(carrier,packed,target,1)&&bot.isEmpty(),"delivery");
        reject(()->Warehouse.deliver(carrier,packed,target,1));
        var tx=new Warehouse();
        tx.write(new Warehouse.Cell(source,2),new ItemStack(Items.STONE));
        source.setItem(2,new ItemStack(Items.SAND));
        reject(tx::commit);
        ok(source.getItem(2).getItem()==Items.SAND,"concurrency");
        var shellStock=new SimpleContainer(5);
        var white=new ItemStack(Items.WHITE_SHULKER_BOX);
        var standard=new ItemStack(Items.SHULKER_BOX);
        var custom=standard.copy();
        custom.set(DataComponents.CUSTOM_NAME,net.minecraft.network.chat.Component.literal("reserved"));
        shellStock.setItem(0,white);shellStock.setItem(1,standard);shellStock.setItem(2,custom);
        shellStock.setItem(3,packed.copy());
        var lab=new Warehouse();lab.index(shellStock,true);
        String boxId="minecraft:shulker_box";
        ok(lab.boxes.size()==2&&lab.stock.isEmpty(),"shells separate from recipe stock");
        ok(lab.displayStock().get(boxId)==1,"empty shells counted once");
        ok(lab.preferShell(Map.of("minecraft:red_shulker_box",1))==null,"different dye");
        ok(boxId.equals(lab.preferShell(Map.of(boxId,1)))&&lab.boxes.getFirst().index()==1,"match shell");
        reject(()->lab.stageEmpty(carrier,"minecraft:white_shulker_box"));
        var vacant=lab.stageEmpty(carrier,boxId);
        ok(bot.isEmpty()&&!shellStock.getItem(1).isEmpty(),"stage only");
        lab.commit();
        ok(shellStock.getItem(1).isEmpty()&&bot.getItem(0).is(Items.SHULKER_BOX),"shell moved");
        ok(!Warehouse.deliver(carrier,vacant,target,1),"wait when full");
        target.clearContent();
        ok(Warehouse.deliver(carrier,vacant,target,1)&&bot.isEmpty()&&Catalog.emptyBox(target.getItem(0)),"empty delivered");
        var rescan=new Warehouse();rescan.index(shellStock,true);
        ok(rescan.preferShell(Map.of(boxId,1))==null,"no duplicate, named or filled box");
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
        var cfg=new Provider.Config(api.replace("/chat/completions",""),"mock",key,2,true,false);
        var out=new Provider.Output(){public void step(String s){}public void delta(String s){}};
        var messages=new ArrayList<Object>();messages.add(Map.of("role","user","content",BoxCrew.JSON.toJson(list)));
        return Provider.run(cfg,messages,mcp==null?null:new Provider.Tools(){
            public List<Object> functions(){return mcp.functions();}
            public void append(com.google.gson.JsonArray requests,List<Object> history){mcp.append(requests,history);}
        },new Provider.Stop(),out);
    }
    static void providerChecks() throws Exception {
        var mockKey=UUID.randomUUID().toString();
        var cfg=new Provider.Config("https://example.org/v1","box-1",mockKey,2,true,true);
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
    static void api() throws Exception {
        providerChecks();
        var cfg=new Settings();cfg.bridge=true;String testKey="session-only-test-value";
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
        api();accessChecks();
        if(args.length>0)mcp(Path.of(args[0]).getParent().resolve("mods"));
        ok(Panel.pack(Panel.unpack("-4 65 789",3)).equals("-4 65 789"),"coordinate roundtrip");
        ok(Panel.pack(new String[]{"","",""}).isBlank(),"optional coordinates");
        reject(()->Order.pos(Panel.pack(new String[]{"1","","3"})));
        var access=RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        try(var resources=new MultiPackResourceManager(PackType.SERVER_DATA,List.of(ServerPacksSource.createVanillaPackSource()))){
            for(var entry:TagLoader.loadTagsForExistingRegistries(resources,access))entry.apply();
            var lookup=net.minecraft.data.registries.VanillaRegistries.createLookup();
            for(var entry:BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(lookup))entry.apply();
            var rm=new Recipes(lookup,resources);
            var book=Catalog.fromManager(rm,FeatureFlags.DEFAULT_FLAGS);
            System.out.println("Server craft outputs = "+book.size());
            testPlanner(book,rm);
            try(var fs=FileSystems.newFileSystem(Path.of(SharedConstants.class.getProtectionDomain().getCodeSource().getLocation().toURI()))){
                var local=Catalog.read(fs.getPath("/data/minecraft/recipe"));
                System.out.println("Local craft outputs = "+local.size());testPlanner(local,rm);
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
