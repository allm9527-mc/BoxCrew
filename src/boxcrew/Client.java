package boxcrew;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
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
    static boolean busy;
    static Minecraft mc(){return Minecraft.getInstance();}
    static void message(String text){
        status=text.lines().findFirst().orElse("");
        details=text;
        if(mc().player!=null && !(mc().screen instanceof Panel))
            mc().player.sendSystemMessage(Component.literal("[备料] "+status));
    }
    static void fail(Exception e){message("已停止 · "+Bridge.error(e));}
    static void world(){
        if(mc().player==null||mc().level==null)throw new IllegalArgumentException("请先进入世界");
    }
    static void stop(){
        generation++;busy=false;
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
                if(model)message("已读取 "+items.size()+" 种材料 · 模型调度中…");
                var future=model?Model.call(cfg,items):CompletableFuture.completedFuture("{}");
                future.whenComplete((result,err)->mc().execute(()->{
                    if(id!=generation)return;
                    busy=false;
                    if(!snapshot.equals(cfg.signature())){message("设置已变动，请重新生成");return;}
                    if(err!=null){message("调度失败 · "+(err.getCause()==null?"请求失败":err.getCause().getMessage()));return;}
                    try{
                        var selected=Model.decide(cfg,items,result);
                        selected.validate(cfg.bridge);
                        plan=selected;signature=snapshot;
                        var lines=new StringBuilder((model?"模型":"本地")+"清单 · "+plan.demand().size()+" 种 / "+
                            plan.demand().values().stream().mapToLong(n->n).sum()+" 件 · "+(plan.craft()?"允许合成":"仅现货")+"\n");
                        lines.append(cfg.bridge?"假人 "+plan.bots():"使用当前账号").append(" · 送往 ").append(cfg.dest.isBlank()?"本人背包":cfg.dest).append('\n');
                        plan.demand().forEach((k,n)->lines.append(Catalog.item(k).getDefaultInstance().getHoverName().getString()).append(" × ").append(n).append("  ").append(k).append('\n'));
                        message(lines.toString());
                    }catch(Exception e){plan=null;message("无法生成 · "+(model?"请核查设置或模型返回的 ID 和数量":Bridge.error(e)));}
                }));
            }catch(Exception e){busy=false;fail(e);}
            catch(LinkageError e){busy=false;message("Litematica 或 MaLiLib 版本不兼容");}
        });
    }

    static void dispatch(boolean execute){
        world();cfg.save();
        if(plan==null||!signature.equals(cfg.signature()))throw new IllegalArgumentException("请按当前设置重新生成清单");
        if(run!=null||busy)throw new IllegalArgumentException("已有操作进行中");
        if(cfg.bridge){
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
    static void spawn(){
        world();
        var names=cfg.workers();
        if(names.isEmpty()||names.size()>8||names.stream().anyMatch(s->!s.matches("[A-Za-z0-9_]{1,16}")))
            throw new IllegalArgumentException("先在假人模式填写 1 至 8 个合法名称");
        for(String n:new LinkedHashSet<>(names))mc().getConnection().sendCommand("player "+n+" spawn");
        message("已请求 Carpet 召唤 "+names+"，请核对服务器反馈");
    }
    @Override public void onInitializeClient(){
        for(String dependency:List.of("malilib","litematica")){
            if(!FabricLoader.getInstance().isModLoaded(dependency))
                throw new IllegalStateException("BoxCrew 客户端缺少前置 "+dependency+"。请安装 MaLiLib 和 Litematica 的 26.1.2 版本。");
        }
        cfg=Settings.load();
        fi.dy.masa.malilib.event.RenderEventHandler.getInstance().registerWorldLastRenderer(Stations.INSTANCE);
        var open=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.boxcrew.panel",GLFW.GLFW_KEY_F7,KeyMapping.Category.MISC));
        var stopKey=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.boxcrew.stop",GLFW.GLFW_KEY_F8,KeyMapping.Category.MISC));
        ClientPlayNetworking.registerGlobalReceiver(BoxCrew.Wire.ID,(pkt,ctx)->{
            if(pkt.data().startsWith("已开始 · "))plan=null;
            message(pkt.data());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((c,m)->{
            if(run!=null)run.end();
            Stations.clear();ContextData.reset();
            cfg.mcp=false;cfg.code=false;
            generation++;busy=false;run=null;plan=null;status="请生成新任务";details="";
        });
        ClientTickEvents.END_CLIENT_TICK.register(m->{
            if(m.player==null)return;
            if(m.player.tickCount%5==0)Stations.update(m);
            while(stopKey.consumeClick())stop();
            while(open.consumeClick())if(m.screen==null&&run==null)m.setScreen(new Panel(null));
            if(run!=null){
                try{
                    if(com.mojang.blaze3d.platform.InputConstants.isKeyDown(m.getWindow(),GLFW.GLFW_KEY_F8)){stop();return;}
                    if(run.tick()){run.end();run=null;}
                }catch(Exception ex){run.end();run=null;fail(ex);}
                catch(LinkageError ex){try{run.end();}catch(LinkageError ignored){}run=null;message("模组 API 不兼容，已停止，请检查 Baritone 版本");}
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
