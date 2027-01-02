package boxcrew;

import carpet.patches.EntityPlayerMPFake;

import java.util.*;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.*;

final class Bridge {
    static final Map<UUID,Job> jobs=new LinkedHashMap<>();
    static final Map<UUID,Integer> last=new HashMap<>();
    static Planner.Book book;
    record Observation(String area,String dimension,String dest,boolean machines,Map<String,Integer> items,int containers,int boxes,Map<String,Integer> packed,long time){}
    static final Map<UUID,Observation> observed=new HashMap<>();
    static long serial;
    static void remember(ServerPlayer p,Order o,Map<String,Integer> stock,int containers,int boxes,Map<String,Integer> packed){
        observed.put(p.getUUID(),new Observation(o.area(),Fleet.world(p),o.dest(),o.machines(),Map.copyOf(stock),containers,boxes,Map.copyOf(packed),System.currentTimeMillis()));
    }
    static Observation recent(ServerPlayer p,Order o){
        var s=observed.get(p.getUUID());
        return s!=null&&s.area.equals(o.area())&&s.dest.equals(o.dest())&&s.machines==o.machines()
            &&s.dimension.equals(Fleet.world(p))&&System.currentTimeMillis()-s.time<300000?s:null;
    }
    static void reload(){book=null;observed.clear();}
    static Planner.Book recipes(ServerLevel level,boolean craft){
        if(!craft)return new Planner.Book();
        if(book==null)book=Catalog.server(level);
        return book;
    }
    static boolean teleport(){return Hub.current!=null&&Hub.current.web.config.teleport();}
    static void clear(){jobs.clear();last.clear();Fleet.members.clear();Fleet.plans.clear();reload();}
    static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
    static void tell(ServerPlayer p,String msg){
        Hub.progress(p,msg);
        if(ServerPlayNetworking.canSend(p,BoxCrew.Wire.ID))
            ServerPlayNetworking.send(p,new BoxCrew.Wire(msg.substring(0,Math.min(msg.length(),28000))));
    }
    static String error(Exception e){return e.getMessage()==null?"任务数据无效":e.getMessage();}
    static void receive(ServerPlayer p,String data){
        try{
            UUID uuid=p.getUUID();
            var request=BoxCrew.JSON.fromJson(data,BoxCrew.Message.class);
            if("stop".equals(request.op())){
                Hub.abort(uuid,"玩家停止了调度");
                cancel(uuid,"玩家停止");Fleet.remove(uuid);return;
            }
            int tick=p.level().getServer().getTickCount();
            check(tick-last.getOrDefault(uuid,-1000)>=10,"请间隔半秒再试");
            last.put(uuid,tick);
            check(Hub.current==null||!Hub.current.requests.containsKey(uuid),"等待模型调度完成");
            check(!jobs.containsKey(uuid)&&assigned(uuid)==null,"已有任务运行中");
            check(!p.isSpectator()&&p.isAlive(),"请退出旁观模式");
            if("status".equals(request.op())){
                var server=p.level().getServer();
                tell(p,"我的权限 · "+Access.describe(server,Access.read(Access.path(server)),p.nameAndId()));
                return;
            }
            var order=request.order();order.validate(true);Access.authorize(p,order);
            boolean inspect="inspect".equals(request.op());
            check(inspect||"run".equals(request.op()),"任务类型无效");
            var approved=Fleet.plans.get(uuid);
            check(inspect||approved==null||approved.ticket()==0,"请通过原调度请求启动");
            start(p,order,inspect,Map.of());
        }catch(Exception e){tell(p,"未启动 · "+error(e));}
    }
    static void launch(ServerPlayer p,int ticket){
        UUID id=p.getUUID();
        var approved=Fleet.plans.get(id);
        check(ticket>0&&approved!=null&&approved.ticket()==ticket,"派单已失效");
        var o=approved.order();
        Fleet.requirePlan(p,o);
        try{
            check(!jobs.containsKey(id)&&assigned(id)==null&&!Fleet.members.containsKey(id),"账号正忙");
            check(p.isAlive()&&!p.isSpectator(),"玩家状态改变");
            o.validate(true);Access.authorize(p,o);
            start(p,o,false,approved.assign());
        }finally{Fleet.plans.remove(id);}
    }
    static void start(ServerPlayer p,Order order,boolean inspect,Map<String,String> assign){
        var uuid=p.getUUID();
        var job=new Job(p,order,inspect,assign);
        if(!inspect){
            Hub.track(p,order,"原版交互 · "+job.team.stream().map(w->w.name()+" "+w.order.demand()).toList());
            Fleet.plans.remove(uuid);observed.clear();
        }
        jobs.put(uuid,job);
        tell(p,(inspect?"正在逐箱盘点 · ":"已开始 · ")+job.team.stream().map(Worker::name).toList());
    }
    static Job assigned(UUID id){
        for(var j:jobs.values())for(var w:j.team)if(!w.done&&w.player.getUUID().equals(id))return j;
        return null;
    }
    static void cancel(UUID id,String reason){
        var j=jobs.remove(id);if(j==null)return;
        j.close();tell(j.owner,"任务停止 · "+reason+j.retained());
    }
    static void tick(MinecraftServer server){
        for(var j:List.copyOf(jobs.values())){
            var id=j.owner.getUUID();
            if(jobs.get(id)!=j)continue;
            try{if(j.tick()){jobs.remove(id);j.close();}}
            catch(Exception e){cancel(id,error(e));}
        }
        if(server.getTickCount()%20==0)for(var m:List.copyOf(Fleet.members.values()))
            if(m.player().isRemoved()||!m.player().isAlive()||!m.scope().dimension().equals(Fleet.world(m.player())))
                Fleet.remove(m.player().getUUID());
    }
    static final class Worker {
        final ServerPlayer player;
        final Order order;
        final BlockPos pad;
        final Fleet.Member member;
        final long ticket=++serial;
        FakeRun run;
        boolean started,collected,done;
        int trips,lastTick;
        String note="";
        Worker(ServerPlayer player,Order order,BlockPos pad,Fleet.Member member){
            this.player=player;this.order=order;this.pad=pad;this.member=member;
        }
        String name(){return player.nameAndId().name();}
        void close(){
            if(run!=null){run.end();run=null;}
            if(member!=null&&started&&!done)try{Fleet.send(member,"stop",ticket,null,List.of(),"派单已停止");}catch(Exception ignored){}
        }
    }
    static final class Job {
        final ServerPlayer owner;
        final ServerLevel level;
        final Order order;
        final boolean startedAsOp,inspect;
        final List<Worker> team=new ArrayList<>();
        final Set<BlockPos> pads=new HashSet<>();
        String failure;
        int age;
        Job(ServerPlayer p,Order o,boolean inspect,Map<String,String> assign){
            owner=p;level=p.level();order=o;this.inspect=inspect;
            startedAsOp=Access.operator(level.getServer(),owner.nameAndId());
            Order.loaded(level,o.station());
            var range=o.range();
            for(var j:jobs.values())if(j.level==level){
                var r=j.order.range();
                check(range[2]<r[0]||r[2]<range[0]||range[3]<r[1]||r[3]<range[1],"该仓区已有任务，请稍候");
            }
            var parts=inspect?Split.parts(o.demand(),1):Split.assigned(o,assign);
            for(int i=0;i<parts.size();i++){
                if(parts.get(i).isEmpty())continue;
                var name=o.bots().get(i);
                var actor=level.getServer().getPlayerList().getPlayerByName(name);
                check(actor!=null&&actor.level()==level&&actor.isAlive()&&actor.gameMode.isSurvival(),"执行者需在同维度生存模式在线 "+name);
                check(assigned(actor.getUUID())==null&&!jobs.containsKey(actor.getUUID()),"执行者忙碌 "+name);
                var sub=new Order(o.area(),o.table(),o.dest(),List.of(),o.craft(),o.machines(),parts.get(i));
                Fleet.Member member=null;BlockPos pad=null;
                if(actor instanceof EntityPlayerMPFake){
                    if(!inspect)pad=choosePad(o.station());
                }else{
                    check(!inspect,"逐箱盘点请使用假人或本地账号");
                    Fleet.requirePlan(p,o);
                    member=Fleet.members.get(actor.getUUID());
                    check(member!=null&&member.player()==actor&&member.scope().accepts(sub,Fleet.world(actor)),"未接管或仓区、工作台、收货点不匹配 "+name);
                    Access.authorize(actor,sub);
                    pad=Order.pos(member.scope().pad());
                }
                if(pad!=null){
                    for(var other:pads)check(other.distSqr(pad)>=9,"请为各账号安排相距至少 3 格的装盒位");
                    pads.add(pad);
                }
                team.add(new Worker(actor,sub,pad,member));
            }
            check(!team.isEmpty(),"没有可派发的任务");
        }
        BlockPos choosePad(BlockPos at){
            for(int r=2;r<=6;r++)for(var pos:BlockPos.betweenClosed(at.offset(-r,0,-r),at.offset(r,0,r))){
                if(Math.max(Math.abs(at.getX()-pos.getX()),Math.abs(at.getZ()-pos.getZ()))!=r)continue;
                if(!BotPath.floor(level,pos)||level.getBlockEntity(pos.below())!=null||!owner.mayInteract(level,pos))continue;
                if(pads.stream().anyMatch(q->q.distSqr(pos)<9))continue;
                if(level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,new net.minecraft.world.phys.AABB(pos)).isEmpty())
                    return pos.immutable();
            }
            throw new IllegalArgumentException("工作台周围找不到独立放盒位");
        }
        String retained(){return " · 已交付 "+trips()+" 盒，请检查执行者背包及装盒位 "+pads.stream().map(Order::coords).toList();}
        int trips(){return team.stream().mapToInt(w->w.run==null?w.trips:w.run.trips).sum();}
        void close(){for(var w:team)w.close();}
        void progress(Worker w,String msg){
            if(!msg.startsWith("任务完成")&&!msg.startsWith("容器 ")&&!msg.startsWith("未全部完成"))
                tell(owner,"执行中 · "+w.name()+" · "+msg.lines().findFirst().orElse(""));
        }
        boolean tick(){
            check(failure==null,failure);
            check(!startedAsOp||Access.operator(level.getServer(),owner.nameAndId()),"OP 权限已撤销");
            check(owner.level()==level&&owner.isAlive()&&!owner.isRemoved()&&!owner.isSpectator(),"玩家离线、死亡或更换维度");
            check(++age<72000,"单次执行已达一小时");
            int now=level.getServer().getTickCount();
            boolean canStart=true;
            for(var w:team){
                if(w.done)continue;
                check(w.player.isAlive()&&!w.player.isRemoved()&&w.player.level()==level&&w.player.gameMode.isSurvival(),"执行者状态改变 "+w.name());
                if(!w.started){
                    if(!canStart)continue;
                    w.started=true;w.lastTick=now;
                    if(w.member==null)w.run=new FakeRun(owner,(EntityPlayerMPFake)w.player,w.order,!inspect,w.pad,pads,s->progress(w,s));
                    else Fleet.send(w.member,"work",w.ticket,w.order,pads.stream().map(Order::coords).toList(),owner.nameAndId().name());
                    progress(w,inspect?"开始盘点":"开始备料 · 装盒位 "+Order.coords(w.pad));
                }
                if(w.run!=null){
                    if(w.run.tick()){
                        check(w.run.completed,w.name()+" · "+w.run.result);
                        w.done=true;w.trips=w.run.trips;
                        if(inspect)tell(owner,w.run.result);
                        w.close();
                    }else w.collected=w.run.collected;
                }else check(now-w.lastTick<300,"接单客户端失去响应 "+w.name());
                if(!w.done&&!w.collected)canStart=false;
            }
            if(!team.stream().allMatch(w->w.done))return false;
            if(!inspect)tell(owner,"任务完成 · 共交付 "+trips()+" 盒 · "+team.stream().map(w->w.name()+" × "+w.trips).toList());
            return true;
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
