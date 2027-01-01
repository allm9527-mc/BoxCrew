package boxcrew;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack;
import carpet.patches.EntityPlayerMPFake;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.phys.*;
import static boxcrew.Bridge.check;

/** Loaded, walkable blocks only. Walk by sending Carpet movement input, never by advancing the entity position. */
final class BotPath {
    final ServerPlayer owner;
    final EntityPlayerMPFake bot;
    final EntityPlayerActionPack keys;
    final ServerLevel level;
    final ArrayDeque<BlockPos> path=new ArrayDeque<>();
    final Set<BlockPos> blocked=new HashSet<>();
    BlockPos target;
    int age,stalled,settle,retries;
    double best=Double.MAX_VALUE;
    BotPath(ServerPlayer owner,EntityPlayerMPFake bot){
        this.owner=owner;
        this.bot=bot;level=bot.level();keys=((ServerPlayerInterface)bot).getActionPack();
    }
    void halt(){keys.stopMovement();}
    void reset(){halt();path.clear();blocked.clear();best=Double.MAX_VALUE;age=stalled=settle=retries=0;target=null;}
    static boolean floor(ServerLevel l,BlockPos pos){
        if(l.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)==null||
            !l.getWorldBorder().isWithinBounds(pos)||!l.isEmptyBlock(pos)||!l.isEmptyBlock(pos.above()))return false;
        var below=pos.below();var state=l.getBlockState(below);
        return state.isCollisionShapeFullBlock(l,below)&&!state.is(Blocks.MAGMA_BLOCK)&&!state.is(Blocks.CACTUS)
            &&!state.is(Blocks.POWDER_SNOW)&&state.getFluidState().isEmpty();
    }
    BlockHitResult ray(Vec3 from,BlockPos at,boolean top){
        var to=at.getCenter().add(0,top?0.49:0,0);
        if(from.distanceTo(to)>bot.blockInteractionRange()-0.1)return null;
        var hit=level.clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,bot));
        return hit.getType()==HitResult.Type.BLOCK&&hit.getBlockPos().equals(at)&&(!top||hit.getDirection()==Direction.UP)?hit:null;
    }
    BlockHitResult approach(BlockPos at,boolean top){
        var hit=ray(bot.getEyePosition(),at,top);
        if(hit!=null&&bot.onGround()&&(!top||!bot.getBoundingBox().intersects(new AABB(at.above())))){
            halt();keys.lookAt(hit.getLocation());
            if(++settle>=3)return hit;
        }else{settle=0;walk(at,top,false);}
        return null;
    }
    record Node(BlockPos pos,int cost,int score,Node parent){}
    boolean stance(BlockPos q,BlockPos at,boolean top,boolean exact){
        if(exact)return q.equals(at);
        if(top&&q.equals(at.above()))return false;
        var eye=Vec3.atBottomCenterOf(q).add(0,bot.getEyeHeight(),0);
        return eye.distanceTo(at.getCenter())<=bot.blockInteractionRange()-0.55&&ray(eye,at,top)!=null;
    }
    void route(BlockPos at,boolean top,boolean exact){
        var from=bot.blockPosition();
        if(retries==1&&Travel.allowed(owner,bot)){
            BlockPos dest=null;double nearest=Double.MAX_VALUE;
            for(var q:BlockPos.betweenClosed(at.offset(-3,-2,-3),at.offset(3,2,3))){
                if(q.distSqr(at)>=nearest||!floor(level,q)||!stance(q,at,top,exact))continue;
                if(!Travel.safe(owner,bot,q))continue;
                nearest=q.distSqr(at);dest=q.immutable();
            }
            if(dest!=null){
                halt();
                if(Travel.request(owner,bot,dest))return;
            }
        }
        var open=new PriorityQueue<Node>(Comparator.comparingInt(Node::score));
        var distance=new HashMap<BlockPos,Integer>();
        open.add(new Node(from,0,0,null));distance.put(from,0);
        for(int i=0;i<2400&&!open.isEmpty();i++){
            var cur=open.poll();var pos=cur.pos();
            if(cur.cost()!=distance.get(pos))continue;
            if((exact||!from.equals(pos))&&floor(level,pos)&&stance(pos,at,top,exact)){
                for(var n=cur;n.parent()!=null;n=n.parent())path.addFirst(n.pos());
                if(path.isEmpty())path.add(pos);
                return;
            }
            for(var d:Direction.Plane.HORIZONTAL){
                var next=pos.relative(d);
                for(int dy:new int[]{0,1,-1}){
                    var q=next.above(dy);
                    if(!floor(level,q)||blocked.contains(q))continue;
                    if(dy>0&&(!level.isEmptyBlock(pos.above(2))||level.getBlockEntity(next)!=null))continue;
                    if(dy<0&&!level.isEmptyBlock(next.above()))continue;
                    int cost=cur.cost()+1+Math.abs(dy);
                    if(cost>=distance.getOrDefault(q,Integer.MAX_VALUE))continue;
                    distance.put(q,cost);open.add(new Node(q,cost,cost+q.distManhattan(at),cur));break;
                }
            }
        }
        throw new IllegalStateException("没有可行步行路径或视线 "+Order.coords(at));
    }
    boolean walk(BlockPos at,boolean top,boolean exact){
        if(!at.equals(target)){reset();target=at.immutable();}
        check(++age<1600,"假人寻路超时 "+Order.coords(at));
        if(exact&&bot.position().distanceToSqr(Vec3.atBottomCenterOf(at))<0.13){halt();return true;}
        if(path.isEmpty()){
            if(!bot.onGround()){halt();return false;}
            check(++retries<=10,"无法到达 "+Order.coords(at));
            route(at,top,exact);
            if(path.isEmpty())return false;
        }
        var next=path.getFirst();var point=Vec3.atBottomCenterOf(next);
        double dist=point.distanceToSqr(bot.position());
        if(dist<0.08){
            path.removeFirst();best=Double.MAX_VALUE;stalled=0;halt();return false;
        }
        if(dist<best-0.015){best=dist;stalled=0;}
        if(++stalled>30||!floor(level,next)){
            blocked.add(next);path.clear();halt();best=Double.MAX_VALUE;stalled=0;return false;
        }
        keys.lookAt(new Vec3(point.x,bot.getEyeY(),point.z));
        keys.setForward(dist<0.36?0.48F:1F);
        if(bot.onGround()&&next.getY()>bot.getY()+0.45)
            keys.start(EntityPlayerActionPack.ActionType.JUMP,EntityPlayerActionPack.Action.once());
        return false;
    }
}
