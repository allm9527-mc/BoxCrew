package boxcrew;

import carpet.patches.EntityPlayerMPFake;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.*;

final class Bridge {
    record Grant(String uuid,String dimension,String area,String table,String dest,List<String> bots,boolean machines){}
    static final Map<UUID,Job> jobs=new LinkedHashMap<>();
    static final Map<UUID,Integer> last=new HashMap<>();
    static Planner.Book book;
    static void reload(){book=null;}
    static void clear(){jobs.clear();last.clear();reload();}
    static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
    static void authorize(ServerPlayer p,Order o) throws Exception {
        var s=p.level().getServer();
        if(!s.isDedicatedServer()&&s.isSingleplayerOwner(p.nameAndId()))return;
        Path file=FabricLoader.getInstance().getConfigDir().resolve("boxcrew-allow.json");
        if(Files.isRegularFile(file)){
            for(var g:BoxCrew.JSON.fromJson(Files.readString(file),Grant[].class)){
                if(g.uuid.equalsIgnoreCase(p.getUUID().toString())&&g.dimension.equals(p.level().dimension().identifier().toString())
                    && Arrays.equals(o.range(),Order.numbers(g.area,4))&&o.station().equals(Order.pos(g.table))
                    && Objects.equals(o.target(),g.dest.isBlank()?null:Order.pos(g.dest))
                    && g.bots.containsAll(o.bots()) && (!o.machines()||g.machines))return;
            }
        }
        throw new IllegalArgumentException("服务器未授权该玩家、仓区、站点、收货点或假人。请核对 boxcrew-allow.json");
    }
    static void tell(ServerPlayer p,String msg){
        if(ServerPlayNetworking.canSend(p,BoxCrew.Wire.ID))
            ServerPlayNetworking.send(p,new BoxCrew.Wire(msg.substring(0,Math.min(msg.length(),28000))));
    }
    static String error(Exception e){return e.getMessage()==null?"任务数据无效":e.getMessage();}
    static void receive(ServerPlayer p,String data){
        try{
            UUID uuid=p.getUUID();
            var request=BoxCrew.JSON.fromJson(data,BoxCrew.Message.class);
            if("stop".equals(request.op())){
                var job=jobs.remove(uuid);
                tell(p,"已停止"+(job==null?"":job.retained()));return;
            }
            int tick=p.level().getServer().getTickCount();
            check(tick-last.getOrDefault(uuid,-1000)>=10,"请间隔半秒再试");
            last.put(uuid,tick);
            check(!jobs.containsKey(uuid),"已有任务运行中");
            check(!p.isSpectator() && p.isAlive(),"请退出旁观模式");
            var order=request.order();
            order.validate(true);
            authorize(p,order);
            var job=new Job(p,order);
            var summary=job.inspect();
            if("inspect".equals(request.op())){tell(p,summary);return;}
            check("run".equals(request.op()),"任务类型无效");
            check(job.ready,"没有可发运的货物或空盒，请先盘点");
            jobs.put(uuid,job);
            tell(p,"已开始 · "+order.bots()+"\n"+summary);
        }catch(Exception e){tell(p,"未启动 · "+error(e));}
    }
    static void tick(MinecraftServer server){
        if(jobs.isEmpty()||server.getTickCount()%5!=0)return;
        var iter=jobs.values().iterator();
        while(iter.hasNext()){
            var job=iter.next();
            var p=server.getPlayerList().getPlayer(job.owner.getUUID());
            if(p!=job.owner){iter.remove();continue;}
            try{if(job.tick())iter.remove();}
            catch(Exception ex){iter.remove();tell(p,"任务停止 · "+error(ex)+job.retained());}
        }
    }
    static final class Worker {
        final EntityPlayerMPFake bot;
        Warehouse.Cell cell;
        ItemStack box;
        int waits,readyTick;
        Worker(EntityPlayerMPFake bot){this.bot=bot;}
        void go(BlockPos at,int seed){
            var l=bot.level();
            Order.loaded(l,at);
            int[][] offsets={{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
            for(int dy:new int[]{0,1,-1,2,-2}){
                for(int i=0;i<8;i++){
                    int[] off=offsets[(i+seed)%8];
                    var pos=at.offset(off[0],dy,off[1]);
                    if(l.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)==null)continue;
                    var floor=l.getBlockState(pos.below());
                    if(!l.isEmptyBlock(pos)||!l.isEmptyBlock(pos.above())||
                       !floor.isCollisionShapeFullBlock(l,pos.below())||floor.getBlock()==Blocks.MAGMA_BLOCK||
                       !l.getWorldBorder().isWithinBounds(pos))continue;
                    check(bot.teleportTo(l,pos.getX()+0.5,pos.getY(),pos.getZ()+0.5,Set.of(),bot.getYRot(),0,false),"假人传送被拒绝");
                    bot.swing(InteractionHand.MAIN_HAND);return;
                }
            }
            throw new IllegalStateException("请在 "+Order.coords(at)+" 旁留出两格高的平坦站位");
        }
    }
    static final class Job {
        final ServerPlayer owner;
        final ServerLevel level;
        final Order order;
        final List<Worker> workers=new ArrayList<>();
        final Map<String,Integer> remaining;
        int trips,cursor;
        boolean ready;
        Job(ServerPlayer p,Order o){
            owner=p;level=p.level();order=o;remaining=new LinkedHashMap<>(o.demand());
            checkStation();
            if(o.target()!=null)destination(o.target());
            for(String name:o.bots()){
                var b=level.getServer().getPlayerList().getPlayerByName(name);
                check(b instanceof EntityPlayerMPFake&&b.level()==level&&b.isAlive()&&!b.isSpectator(),"请先在同维度召唤可用的 Carpet 假人 "+name);
                check(jobs.values().stream().noneMatch(j->j.workers.stream().anyMatch(w->w.bot==b)),"假人正在其他任务中 "+name);
                workers.add(new Worker((EntityPlayerMPFake)b));
            }
            if(book==null&&order.craft())book=Catalog.server(level);
        }
        void checkStation(){
            var at=order.station();
            Order.loaded(level,at);
            check(level.getBlockState(at).getBlock()==Blocks.CRAFTING_TABLE&&owner.mayInteract(level,at),"站点需要是可使用的工作台");
        }
        BaseContainerBlockEntity destination(BlockPos pos){
            Order.loaded(level,pos);
            var e=level.getBlockEntity(pos);
            check((e instanceof BarrelBlockEntity||e instanceof ChestBlockEntity)
                &&Warehouse.usable(owner,(BaseContainerBlockEntity)e),"收货点应为可使用的箱子或木桶");
            return (BaseContainerBlockEntity)e;
        }
        Planner planner(){
            if(book==null&&order.craft())book=Catalog.server(level);
            return new Planner(order.craft()?book:new Planner.Book(),Catalog::limit);
        }
        String inspect(){
            var w=Warehouse.scan(order,owner);
            var plan=planner();
            var b=plan.next(remaining,w.stock,27,order.craft());
            ready=!b.cargo.isEmpty()&&!w.boxes.isEmpty();
            return summary(w.containers,w.skipped,w.boxes.size(),remaining,w.stock,b,plan,order.craft());
        }
        String retained(){
            var bots=workers.stream().filter(w->w.box!=null).map(w->w.bot.getGameProfile().name()).toList();
            return " · 已交付 "+trips+" 盒"+(bots.isEmpty()?"":" · 在途盒请查假人背包 "+bots);
        }
        boolean tick(){
            check(owner.level()==level&&owner.isAlive()&&!owner.isSpectator(),"玩家离线、死亡或更换维度");
            int start=cursor;
            int now=level.getServer().getTickCount();
            boolean loaded=false,delivered=false;
            Warehouse snapshot=null;
            for(int k=0;k<workers.size();k++){
                int i=(start+k)%workers.size();
                var w=workers.get(i);
                check(w.bot.isAlive()&&!w.bot.isRemoved()&&w.bot.level()==level&&!w.bot.isSpectator(),"假人状态改变");
                if(w.box!=null){
                    if(now<w.readyTick)continue;
                    var to=order.target();
                    if(w.waits==0||w.waits%40==0)w.go(to==null?owner.blockPosition():to,i);
                    boolean sent;
                    if(to==null){
                        if(w.bot.distanceToSqr(owner)>36){w.waits=0;continue;}
                        sent=Warehouse.deliver(w.cell,w.box,owner.getInventory(),36);
                    }else{
                        var c=destination(to);
                        sent=Warehouse.deliver(w.cell,w.box,c,c.getContainerSize());
                        var other=Order.partner(level,to);
                        if(!sent&&!other.equals(to))sent=Warehouse.deliver(w.cell,w.box,destination(other),27);
                    }
                    if(!sent){
                        if(w.waits++%80==0)tell(owner,"收货空间不足，等待空位"+retained());
                        continue;
                    }
                    w.box=null;w.cell=null;w.waits=0;trips++;delivered=true;
                    tell(owner,"已交付 "+trips+" 盒 · "+w.bot.getGameProfile().name()+" · 待装 "+remaining.size()+" 种");
                    continue;
                }
                if(remaining.isEmpty()||loaded)continue;
                checkStation();
                // At most one warehouse read and one new shipment per dispatch interval.
                if(snapshot==null)snapshot=Warehouse.scan(order,owner);
                var wh=snapshot;
                if(wh.boxes.isEmpty())continue;
                var cell=Warehouse.free(w.bot.getInventory(),36,wh.boxes.getFirst().get());
                if(cell==null)continue;
                int slots=0;
                for(var e:remaining.entrySet()){
                    int cap=Catalog.limit(e.getKey());
                    if(cap>0)slots+=(e.getValue()+cap-1)/cap;
                }
                int free=(int)workers.stream().filter(worker->worker.box==null).count();
                int share=Math.clamp((slots+free-1)/free,1,27);
                if(wh.boxes.size()<free)share=27;
                var b=planner().next(remaining,wh.stock,share,order.craft());
                if(b.cargo.isEmpty())break;
                for(var s:b.steps)Catalog.verify(level,s);
                w.go(order.station(),i);
                var packed=wh.stage(b,cell);
                wh.commit();w.cell=cell;w.box=packed;
                w.readyTick=now+Math.max(15,workers.size()*5);
                loaded=true;cursor=(i+1)%workers.size();
                b.cargo.forEach((id,n)->Planner.add(remaining,id,-n));
            }
            if(workers.stream().anyMatch(w->w.box!=null))return false;
            if(remaining.isEmpty()){tell(owner,"任务完成 · 共交付 "+trips+" 盒");return true;}
            if(delivered)return false;
            if(snapshot!=null&&workers.stream().anyMatch(w->Warehouse.free(w.bot.getInventory(),36,new ItemStack(Items.SHULKER_BOX))!=null)){
                var plan=planner();
                var b=plan.next(remaining,snapshot.stock,27,order.craft());
                var info=summary(snapshot.containers,snapshot.skipped,snapshot.boxes.size(),remaining,snapshot.stock,b,plan,order.craft());
                tell(owner,"未全部完成 · 缺料或缺空盒 · 已交付 "+trips+" 盒\n"+info);return true;
            }
            tell(owner,"假人背包已满"+retained());return true;
        }
    }
    static String summary(int count,int skipped,int boxes,Map<String,Integer> demand,Map<String,Integer> stock,Planner.Batch b,Planner plan,boolean craft){
        var s=new StringBuilder("容器 "+count+" · 跳过 "+skipped+" · 空盒 "+boxes+" · 试算首批 "+b.slots+" 格\n");
        s.append("装盒 ").append(b.cargo).append("\n原料及现货 ").append(b.take).append("\n合成 ").append(b.craftTotals()).append("\n");
        for(var e:demand.entrySet()){
            var id=e.getKey();int have=stock.getOrDefault(id,0);
            s.append(id).append(" 需 ").append(e.getValue()).append(" 现有 ").append(have);
            if(craft&&have<e.getValue())s.append(" · ").append(plan.explain(id,stock));
            s.append('\n');
        }
        return s.toString().replace("minecraft:","");
    }
}
