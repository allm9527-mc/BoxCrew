package boxcrew;

import java.util.*;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import static boxcrew.Client.*;
import static boxcrew.Bridge.check;

/** Explicitly enabled for one connection and one set of local coordinates only. */
final class Volunteer {
    static String session="";
    static Fleet.Scope scope;
    static long ticket;
    static int joinedAt,lastReply;
    static boolean enabled,reported;
    static String dimension(){return mc().level.dimension().identifier().toString();}
    static Fleet.Scope area(){
        return new Fleet.Scope(cfg.area,cfg.table,cfg.dest,cfg.pad,cfg.craft,cfg.machines,dimension());
    }
    static void send(String op,String note,int trips){
        if(session.isEmpty()||mc().player==null||!ClientPlayNetworking.canSend(BoxCrew.FleetWire.ID))return;
        var r=new Fleet.Packet(op,session,ticket,op.equals("join")?scope:null,null,List.of(),
            note.substring(0,Math.min(100,note.length())),trips);
        ClientPlayNetworking.send(new BoxCrew.FleetWire(BoxCrew.JSON.toJson(r)));
    }
    static void toggle(){
        world();
        if(!session.isEmpty()){leave(true);message("已退出接管");return;}
        check(hub&&features.contains("player_actions")&&features.contains("fleet")&&ClientPlayNetworking.canSend(BoxCrew.FleetWire.ID),"该服务器未开放账号接单");
        check(!busy&&run==null,"请先停止现有任务");
        check(!cfg.dest.isBlank()&&!cfg.pad.isBlank(),"接单需填写固定收货箱和放盒空位");
        LocalRun.checkBaritone();
        scope=area();scope.validate();
        session=UUID.randomUUID().toString();joinedAt=connectedTicks;
        send("join","",0);message("正在登记接管范围…");
    }
    static void leave(boolean notify){
        if(notify)send("leave","",0);
        if(ticket!=0&&run!=null){run.end();run=null;}
        enabled=false;scope=null;session="";ticket=0;reported=false;
    }
    static void finish(boolean ok,String why){
        if(ticket==0)return;
        send(ok?"done":"failed",why,run==null?0:run.trips);
        ticket=0;reported=false;
    }
    static void receive(String json){
        try{
            var r=BoxCrew.JSON.fromJson(json,Fleet.Packet.class);
            if(session.isEmpty()||!session.equals(r.session()))return;
            if("off".equals(r.op())){leave(false);message("服务端已关闭接管");return;}
            if("joined".equals(r.op())){enabled=true;message(r.text());return;}
            if("ack".equals(r.op())&&ticket==r.task()){lastReply=connectedTicks;return;}
            if("stop".equals(r.op())&&ticket!=0&&ticket==r.task()){
                leave(true);message("派单中止，已归还操作权，请检查背包");return;
            }
            if(!"work".equals(r.op())||!enabled||ticket!=0||r.task()<=0)return;
            ticket=r.task();lastReply=connectedTicks;reported=false;
            check(run==null&&!busy&&mc().screen==null,"当前账号正在操作");
            var o=r.order();o.validate(false);
            check(o.bots().isEmpty()&&scope.equals(area())&&scope.accepts(o,dimension()),"派单超出本机授权范围");
            check(r.pads().size()<=8&&r.pads().stream().map(Order::pos).anyMatch(Order.pos(scope.pad())::equals),"放盒位不匹配");
            var reserved=r.pads().stream().map(Order::pos).collect(Collectors.toSet());
            run=new LocalRun(o,true,scope.pad(),reserved);
            message("接单 #"+ticket+" · "+o.demand().size()+" 种材料 · 按 F8 退出");
            send("pulse","已接单",0);
        }catch(Exception|LinkageError e){
            var reason=e.getMessage()==null?"接单失败":e.getMessage();
            finish(false,reason);message("接单失败 · "+reason);
        }
    }
    static void tick(){
        if(session.isEmpty())return;
        if(!enabled&&connectedTicks-joinedAt>150){leave(true);return;}
        if(!mc().player.isAlive()||!scope.equals(area())||ticket!=0&&connectedTicks-lastReply>240){
            leave(true);message("接管范围、连接或玩家状态改变，已退出");return;
        }
        if(ticket==0||run==null)return;
        if(run.collected&&!reported){send("collected","",0);reported=true;}
        if(connectedTicks%30==0)send("pulse",run.activity,run.trips);
    }
}
