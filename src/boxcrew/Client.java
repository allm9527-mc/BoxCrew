package boxcrew;

import java.nio.file.*;
import java.util.*;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.minecraft.client.*;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class Client implements ClientModInitializer {
    public static boolean recoveringBox(){return run!=null&&run.digging;}
    static Settings cfg;
    static Order plan;
    static String signature="",status="选择投影后生成清单",details="";
    static LocalRun run;
    static volatile int generation;
    static boolean busy,hub,ready;
    static int connectedTicks;
    record Pending(Order scope,boolean team,boolean chat,String pad,String dimension,int expires){}
    static Pending auto;
    static boolean awaitingLaunch;
    static String service="未连接",pending="";
    static List<String> features=List.of();
    static void scan(){
        world();
        if(!ClientPlayNetworking.canSend(BoxCrew.HubWire.ID)){
            service=ClientPlayNetworking.canSend(BoxCrew.Wire.ID)?"旧版服务已禁用，请升级":"未发现兼容的 BoxCrew 0.7+ 调度接口";return;
        }
        service="查询服务器能力…";
        ClientPlayNetworking.send(new BoxCrew.HubWire(BoxCrew.JSON.toJson(new Hub.Request("hello",0,"",null))));
    }
    static void accept(Order selected,String source){
        selected.validate(cfg.bridge);
        plan=selected;signature=cfg.signature();
        var lines=new StringBuilder(source+"清单 · "+plan.demand().size()+" 种 / "+
            plan.demand().values().stream().mapToLong(n->n).sum()+" 件 · "+(plan.craft()?"允许合成":"仅现货")+"\n");
        lines.append(cfg.bridge?"执行者 "+plan.bots():"使用当前账号").append(" · 送往 ").append(cfg.dest.isBlank()?"本人背包":cfg.dest).append('\n');
        plan.demand().forEach((k,n)->lines.append(Catalog.item(k).getDefaultInstance().getHoverName().getString()).append(" × ").append(n).append("  ").append(k).append('\n'));
        message(lines.toString());
    }
    static void remote(String data){
        try{
            var r=BoxCrew.JSON.fromJson(data,Hub.Reply.class);
            if(r.type().equals("hello")){
                hub=!r.features().isEmpty();service=hub?"BoxCrew "+r.text():r.text();
                ready=r.ready();features=List.copyOf(r.features());
                if(mc().screen instanceof Panel p&&p.tab==2)p.refresh();return;
            }
            if(r.id()!=generation||!busy)return;
            ready=r.ready();
            if(r.type().equals("step")){message("服务端 · "+r.text());return;}
            if(auto!=null){
                var task=auto;
                if(r.type().equals("error")){clearPending();message("调度停止 · "+r.text());return;}
                if(awaitingLaunch){
                    if(r.type().equals("launched"))clearPending();
                    return;
                }
                Bridge.check("dispatch".equals(r.type())&&pending.equals(cfg.signature())&&task.dimension.equals(Volunteer.dimension()),
                    "设置或维度已变化，请重新提交");
                var order=r.order();
                Agent.verify(task.scope,order,task.team,task.chat);
                Bridge.check(Volunteer.session.isEmpty()&&run==null,"账号正在执行其他任务");
                ContextData.demand=Map.copyOf(order.demand());
                message("模型派单 · "+Hub.summary(order).lines().findFirst().orElse("")+" · "+order.demand().entrySet().stream().limit(4).toList());
                if(task.team){
                    awaitingLaunch=true;
                    ClientPlayNetworking.send(new BoxCrew.HubWire(BoxCrew.JSON.toJson(new Hub.Request("launch",generation,"",null))));
                }else{
                    clearPending();
                    Bridge.check(mc().screen==null,"请关闭其他界面后重新发起");
                    run=new LocalRun(order,true,task.pad);
                    message("开始逐箱盘点 · F8 停止");
                }
                return;
            }
            busy=false;
            if(!r.type().equals("plan")){message("调度失败 · "+r.text());return;}
            if(!pending.equals(cfg.signature())){message("设置已变动，请重新生成");return;}
            var o=r.order();var base=cfg.order(ContextData.demand,cfg.workers(),true);
            if(!base.area().equals(o.area())||!base.table().equals(o.table())||!base.dest().equals(o.dest())
                ||!base.bots().containsAll(o.bots())||o.machines()!=base.machines()||o.craft()&&!base.craft()
                ||o.demand().entrySet().stream().anyMatch(e->e.getValue()>base.demand().getOrDefault(e.getKey(),0)))
                throw new IllegalArgumentException("服务器返回的清单超出本次请求范围");
            accept(o,r.text());
        }catch(Exception e){plan=null;clearPending();fail(e);}
        catch(LinkageError e){clearPending();message("模组联动接口不兼容，请检查版本");}
    }
    static Minecraft mc(){return Minecraft.getInstance();}
    static void message(String text){
        status=text.lines().findFirst().orElse("");
        details=text;
        if(mc().player!=null && !(mc().screen instanceof Panel))
            mc().player.sendSystemMessage(Lang.chat(status));
    }
    static void fail(Exception e){message("已停止 · "+Bridge.error(e));}
    static void world(){
        if(mc().player==null||mc().level==null)throw new IllegalArgumentException("请先进入世界");
    }
    static void clearPending(){busy=false;auto=null;awaitingLaunch=false;}
    static void stop(){
        generation++;clearPending();
        Volunteer.leave(true);
        if(run!=null){run.end();run=null;}
        if(mc().player!=null&&ClientPlayNetworking.canSend(BoxCrew.Wire.ID))send("stop",null);
        message("已停止。请检查背包、光标、装盒位及在途货物");
    }
    static void send(String op,Order order){
        if(!ClientPlayNetworking.canSend(BoxCrew.Wire.ID))throw new IllegalStateException("服务器未安装 BoxCrew，请切换当前账号模式");
        String json=BoxCrew.JSON.toJson(new BoxCrew.Message(op,order));
        if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>29000)throw new IllegalArgumentException("清单过长，请分批");
        ClientPlayNetworking.send(new BoxCrew.Wire(json));
    }

    static boolean chat(String line){
        String prompt=Agent.mention(line);
        if(prompt==null)return true;
        try{
            switch(prompt.toLowerCase(Locale.ROOT)){
                case "停止","取消","停止任务","stop","cancel" -> stop();
                case "进度","状态","status","progress" -> mc().player.sendSystemMessage(Lang.chat(status));
                case "","帮助","help" -> mc().player.sendSystemMessage(Component.translatable("boxcrew.ui.chat_prefix",Component.translatable("boxcrew.ui.chat_help")));
                default -> start(prompt);
            }
        }catch(Exception e){fail(e);}
        catch(LinkageError e){message("联动接口不兼容，请同步更新模组");}
        return false;
    }
    // Only an explicit local chat request or Start button can arm this connection.
    static void start(String chatPrompt){
        world();
        boolean chat=chatPrompt!=null;
        Bridge.check(run==null&&!busy&&Volunteer.session.isEmpty(),"当前账号正在执行任务或接单，请先停止");
        Bridge.check(chat||!cfg.file.isBlank(),"先选择 .litematic 文件");
        Bridge.check(hub&&features.contains("auto_dispatch")&&ClientPlayNetworking.canSend(BoxCrew.HubWire.ID),
            "自动执行需要 BoxCrew 0.9+ 专用服，请检查服务接口");
        Bridge.check(ready,"请服主先在管理台配置模型");
        cfg.save();
        int id=++generation;
        plan=null;busy=true;pending=cfg.signature();
        var dim=Volunteer.dimension();
        if(mc().screen instanceof Panel)mc().setScreen(null);
        message(chat?"正在提交聊天需求…":"读取投影需求…");
        mc().schedule(()->{
            if(id!=generation)return;
            try{
                world();
                Bridge.check(cfg.signature().equals(pending)&&dim.equals(Volunteer.dimension()),"设置或维度已改变");
                var scope=Stations.scope(cfg,chat?Map.of():Projection.load(cfg.file));
                String pad=cfg.bridge?"":Stations.pad(cfg,scope);
                if(!cfg.bridge)LocalRun.checkBaritone();
                String prompt=chat?chatPrompt:cfg.prompt.isBlank()?Lang.ui("full_order"):Lang.prompt(cfg.prompt);
                var op=(cfg.bridge?"team_":"")+(chat?"chat":"start");
                String json=BoxCrew.JSON.toJson(new Hub.Request(op,id,prompt,scope));
                Bridge.check(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=29000,"清单太长，请分批");
                auto=new Pending(scope,cfg.bridge,chat,pad,dim,connectedTicks+20000);
                message("已提交 · 仓区 "+scope.area()+" · "+(cfg.bridge?"服务端派单":"当前账号 · 放盒 "+pad)+" · F8 停止");
                ClientPlayNetworking.send(new BoxCrew.HubWire(json));
            }catch(Exception e){clearPending();fail(e);}
            catch(LinkageError e){clearPending();message("Litematica 或寻路接口不兼容");}
        });
    }

    static void prepare(boolean model){
        world();cfg.save();
        if(busy||run!=null)throw new IllegalStateException("已有操作进行中");
        if(cfg.file.isBlank())throw new IllegalArgumentException("先选择 .litematic 文件");
        if(model&&cfg.prompt.isBlank())throw new IllegalArgumentException("请输入调度指令");
        plan=null;busy=true;
        int id=++generation;
        var snapshot=cfg.signature();
        message("正在读取 Litematica 材料表…");
        // Litematica uses the world, its registry and material caches. Stay on the game thread.
        mc().schedule(()->{
            if(id!=generation)return;
            try{
                if(!FabricLoader.getInstance().isModLoaded("litematica"))throw new IllegalArgumentException("客户端需要 Litematica");
                var items=Projection.load(cfg.file);
                ContextData.demand=Map.copyOf(items);
                var original=cfg.order(items,cfg.workers(),true);original.validate(cfg.bridge);
                if(hub&&ClientPlayNetworking.canSend(BoxCrew.HubWire.ID)){
                    var req=new Hub.Request(model?"agent":"plan",id,model?Lang.prompt(cfg.prompt):"",original);
                    String json=BoxCrew.JSON.toJson(req);
                    if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>29000)throw new IllegalArgumentException("请分批提交");
                    pending=snapshot;message("已提交 "+items.size()+" 种材料 · 等待服务端");
                    ClientPlayNetworking.send(new BoxCrew.HubWire(json));
                }else{
                    busy=false;
                    if(model)throw new IllegalArgumentException("本服未开放模型调度，请在服务接口页重新检测");
                    accept(original,"本地");
                }
            }catch(Exception e){busy=false;fail(e);}
            catch(LinkageError e){busy=false;message("Litematica 或 MaLiLib 版本不兼容");}
        });
    }

    static void dispatch(boolean execute){
        world();cfg.save();
        if(plan==null||!signature.equals(cfg.signature()))throw new IllegalArgumentException("请按当前设置重新生成清单");
        if(run!=null||busy)throw new IllegalArgumentException("已有操作进行中");
        if(!cfg.bridge&&!Volunteer.session.isEmpty())throw new IllegalArgumentException("请先退出接管");
        if(cfg.bridge){
            if(mc().getSingleplayerServer()==null&&!features.contains("player_actions"))
                throw new IllegalStateException("派单需要 0.7.0 及以上版本，请同步更新服务端并重新检测");
            send(execute?"run":"inspect",plan);
            message("正在请求服务器…");
        }else{
            try{run=new LocalRun(plan,execute,cfg.pad);}
            catch(RuntimeException ex){throw ex;}
            catch(Exception ex){throw new IllegalStateException("工作台配方读取失败",ex);}
            if(execute)plan=null;
            mc().setScreen(null);
            message("开始逐箱盘点 · 按住 F8 紧急停止");
        }
    }
    static void checkOnline(){
        world();
        var names=cfg.workers();
        if(names.isEmpty()||names.size()>8)throw new IllegalArgumentException("请填写 1 至 8 个在线执行者");
        var connection=mc().getConnection();
        var missing=names.stream().filter(n->connection.getPlayerInfoIgnoreCase(n)==null).toList();
        message(missing.isEmpty()?"已确认在线 "+names:"未在在线列表中找到 "+missing);
    }
    @Override public void onInitializeClient(){
        for(String dependency:List.of("malilib","litematica")){
            if(!FabricLoader.getInstance().isModLoaded(dependency))
                throw new IllegalStateException(Lang.ui("missing_dependency",dependency));
        }
        cfg=Settings.load();
        net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents.ALLOW_CHAT.register(Client::chat);
        fi.dy.masa.malilib.event.RenderEventHandler.getInstance().registerWorldLastRenderer(Stations.INSTANCE);
        var open=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.boxcrew.panel",GLFW.GLFW_KEY_F7,KeyMapping.Category.MISC));
        var stopKey=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.boxcrew.stop",GLFW.GLFW_KEY_F8,KeyMapping.Category.MISC));
        ClientPlayNetworking.registerGlobalReceiver(BoxCrew.FleetWire.ID,(pkt,ctx)->Volunteer.receive(pkt.data()));
        ClientPlayNetworking.registerGlobalReceiver(BoxCrew.Wire.ID,(pkt,ctx)->{
            if(pkt.data().startsWith("接管失败"))Volunteer.leave(false);
            if(pkt.data().startsWith("已开始 · "))plan=null;
            message(pkt.data());
        });
        ClientPlayNetworking.registerGlobalReceiver(BoxCrew.HubWire.ID,(pkt,ctx)->remote(pkt.data()));
        ClientPlayConnectionEvents.JOIN.register((c,s,m)->{connectedTicks=0;service="正在检测服务器…";});
        ClientPlayConnectionEvents.DISCONNECT.register((c,m)->{
            Volunteer.leave(false);
            if(run!=null)run.end();
            Stations.clear();ContextData.reset();
            hub=false;ready=false;features=List.of();service="未连接";connectedTicks=0;
            generation++;clearPending();run=null;plan=null;status="请生成新任务";details="";
        });
        ClientTickEvents.END_CLIENT_TICK.register(m->{
            if(m.player==null)return;
            if(++connectedTicks==4||connectedTicks==50&&!hub)scan();
            if(connectedTicks%400==0&&hub&&!busy)scan();
            if(m.player.tickCount%5==0)Stations.update(m);
            if(auto!=null&&(connectedTicks>auto.expires||!auto.dimension.equals(Volunteer.dimension())||!m.player.isAlive())){
                stop();message("自动调度已超时或玩家状态改变");return;
            }
            Volunteer.tick();
            while(stopKey.consumeClick())stop();
            while(open.consumeClick())if(m.screen==null&&run==null)m.setScreen(new Panel(null));
            if(run!=null){
                try{
                    if(com.mojang.blaze3d.platform.InputConstants.isKeyDown(m.getWindow(),GLFW.GLFW_KEY_F8)){stop();return;}
                    if(run.tick()){Volunteer.finish(run.completed,run.result);run.end();run=null;}
                }catch(Exception ex){Volunteer.finish(false,Bridge.error(ex));run.end();run=null;fail(ex);}
                catch(LinkageError ex){Volunteer.finish(false,"模组 API 不兼容");try{run.end();}catch(LinkageError ignored){}run=null;message("模组 API 不兼容，已停止，请检查 Baritone 版本");}
            }
        });
    }
}
final class Projection {
    static Map<String,Integer> load(String file) throws Exception {
        Path root=Settings.root().toRealPath();
        Path path=root.resolve(file).toRealPath();
        if(!path.startsWith(root)||!file.toLowerCase(Locale.ROOT).endsWith(".litematic")||Files.size(path)>128L*1024*1024)
            throw new IllegalArgumentException("请选择 schematics 内有效投影，最大 128 MiB");
        var sch=fi.dy.masa.litematica.schematic.LitematicaSchematic.createFromFile(path.getParent(),path.getFileName().toString());
        if(sch==null)throw new IllegalArgumentException("投影读取失败");
        var result=new TreeMap<String,Integer>();
        for(var entry:fi.dy.masa.litematica.materials.MaterialListUtils.createMaterialListFor(sch)){
            if(!entry.getStack().isEmpty()&&entry.getCountTotal()>0)
                Planner.add(result,Catalog.id(entry.getStack()),entry.getCountTotal());
        }
        if(result.isEmpty())throw new IllegalArgumentException("投影没有有效材料");
        return result;
    }
}
