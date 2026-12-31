package boxcrew;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import static boxcrew.Bridge.check;

/** Session-only opt-in. Workers accept bounded material orders, never commands or arbitrary inputs. */
final class Fleet {
    record Scope(String area,String table,String dest,String pad,boolean craft,boolean machines,String dimension){
        void validate(){
            new Order(area,table,dest,List.of(),false,false,Map.of()).range();
            Order.pos(table);Order.pos(dest);Order.pos(pad);
        }
        boolean accepts(Order o,String world){
            return world.equals(dimension)&&Arrays.equals(o.range(),Order.numbers(area,4))&&Order.pos(table).equals(o.station())
                &&Order.pos(dest).equals(o.target())&&(craft||!o.craft())&&(machines||!o.machines());
        }
    }
    record Packet(String op,String session,long task,Scope scope,Order order,List<String> pads,String text,int trips){}
    record Member(ServerPlayer player,String session,Scope scope){}
    record Approved(Order order,long until,String dimension){}
    static final Map<UUID,Member> members=new HashMap<>();
    static final Map<UUID,Approved> plans=new HashMap<>();
    static String world(ServerPlayer p){return p.level().dimension().identifier().toString();}
    static void approve(ServerPlayer p,Order o){
        plans.put(p.getUUID(),new Approved(o,System.currentTimeMillis()+300000L,world(p)));
    }
    static void requirePlan(ServerPlayer p,Order o){
        var a=plans.get(p.getUUID());
        check(a!=null&&a.order.equals(o)&&a.until>System.currentTimeMillis()&&a.dimension.equals(world(p)),
            "真人接单需要 5 分钟内的新模型清单，禁止手动派单");
    }
    static void send(Member m,String op,long task,Order order,List<String> pads,String text){
        String data=BoxCrew.JSON.toJson(new Packet(op,m.session,task,null,order,pads,text,0));
        check(data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=29000,"接单数据过大，请分批");
        check(ServerPlayNetworking.canSend(m.player,BoxCrew.FleetWire.ID),"接单客户端离线");
        ServerPlayNetworking.send(m.player,new BoxCrew.FleetWire(data));
    }
    static void remove(UUID id){
        plans.remove(id);
        var m=members.remove(id);
        if(m==null)return;
        var job=Bridge.assigned(id);
        if(job!=null)Bridge.cancel(job.owner.getUUID(),"接单账号已退出");
        try{send(m,"off",0,null,List.of(),"接管已关闭");}catch(Exception ignored){}
    }
    static void receive(ServerPlayer p,String data){
        UUID id=p.getUUID();
        try{
            var r=BoxCrew.JSON.fromJson(data,Packet.class);
            if("join".equals(r.op)){
                check(Hub.current!=null&&p.gameMode.isSurvival()&&p.isAlive(),"需要专用服和生存模式");
                check(!members.containsKey(id)&&Bridge.assigned(id)==null&&!Bridge.jobs.containsKey(id),"请先退出当前任务");
                UUID.fromString(r.session);
                r.scope.validate();
                check(world(p).equals(r.scope.dimension),"维度已变更");
                Access.authorize(p,new Order(r.scope.area,r.scope.table,r.scope.dest,List.of(),r.scope.craft,r.scope.machines,Map.of()));
                var m=new Member(p,r.session,r.scope);
                send(m,"joined",0,null,List.of(),"接管已开启，等待模型派单 · F8 退出");members.put(id,m);
                return;
            }
            Member m=members.get(id);
            if(m==null||m.player!=p||!m.session.equals(r.session))return;
            if("leave".equals(r.op)){remove(id);return;}
            var j=Bridge.assigned(id);if(j==null)return;
            for(var w:j.team)if(w.player==p&&w.ticket==r.task&&w.started&&!w.done){
                w.lastTick=p.level().getServer().getTickCount();
                switch(r.op){
                    case "pulse" -> {
                        send(m,"ack",w.ticket,null,List.of(),"");
                        if(r.text!=null&&r.text.length()<=120&&!r.text.equals(w.note)){
                            w.note=r.text;j.progress(w,"客户端 · "+r.text.replaceAll("[\\p{Cntrl}§]",""));
                        }
                    }
                    case "collected" -> w.collected=true;
                    case "done" -> {w.done=true;w.trips=Math.clamp(r.trips,0,100000);}
                    case "failed" -> {
                        String reason=Objects.toString(r.text,"").replaceAll("[\\p{Cntrl}§]","");
                        j.failure=p.nameAndId().name()+" 客户端停止 · "+reason.substring(0,Math.min(100,reason.length()));
                    }
                }
            }
        }catch(Exception e){Bridge.tell(p,"接管失败 · "+Bridge.error(e));}
    }
}
