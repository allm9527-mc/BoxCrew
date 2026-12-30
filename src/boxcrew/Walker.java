package boxcrew;

import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;

/** Finds a visible interaction face on a flat warehouse floor. Never digs a route. */
final class Walker {
    final Minecraft mc=Client.mc();
    final LocalPlayer p=mc.player;
    final Level level=mc.level;
    final Deque<BlockPos> path=new ArrayDeque<>();
    int ticks,settle;
    boolean moving;
    void stop(){
        if(moving)mc.options.keyUp.setDown(false);
        moving=false;
    }
    void reset(){stop();path.clear();ticks=settle=0;}
    boolean ground(BlockPos pos){
        if(!level.isLoaded(pos)||!level.isEmptyBlock(pos)||!level.isEmptyBlock(pos.above()))return false;
        var floor=level.getBlockState(pos.below());
        return floor.isCollisionShapeFullBlock(level,pos.below()) && floor.getBlock()!=Blocks.MAGMA_BLOCK
            && floor.getBlock()!=Blocks.ICE && floor.getBlock()!=Blocks.PACKED_ICE && floor.getBlock()!=Blocks.BLUE_ICE;
    }
    void look(Vec3 point){
        var d=point.subtract(p.getEyePosition());
        p.setYRot((float)Math.toDegrees(Math.atan2(-d.x,d.z)));
        p.setXRot((float)-Math.toDegrees(Math.atan2(d.y,Math.hypot(d.x,d.z))));
    }
    BlockHitResult ray(Vec3 from,BlockPos at,boolean top){
        Vec3 to=at.getCenter().add(0,top?0.49:0,0);
        if(from.distanceTo(to)>p.blockInteractionRange()-0.08)return null;
        var hit=level.clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,p));
        if(hit.getType()!=HitResult.Type.BLOCK||!hit.getBlockPos().equals(at)||(top&&hit.getDirection()!=Direction.UP))return null;
        return hit;
    }
    void route(BlockPos at,boolean top,boolean pickup){
        var seen=new HashMap<BlockPos,BlockPos>();
        var open=new ArrayDeque<BlockPos>();
        var start=p.blockPosition();open.add(start);seen.put(start,null);
        while(!open.isEmpty()&&seen.size()<=4096){
            BlockPos here=open.remove();
            var eye=Vec3.atBottomCenterOf(here).add(0,p.getEyeHeight(),0);
            if(pickup?here.equals(at):(!top||!here.equals(at.above()))&&ray(eye,at,top)!=null){
                for(var q=here;q!=null&&!q.equals(start);q=seen.get(q))path.addFirst(q);
                if(path.isEmpty())path.add(here);
                return;
            }
            for(var step:new Direction[]{Direction.EAST,Direction.WEST,Direction.NORTH,Direction.SOUTH}){
                var next=here.relative(step);
                if(!seen.containsKey(next)&&ground(next)){
                    seen.put(next,here);open.add(next);
                }
            }
        }
        throw new IllegalStateException("平地不可达或被遮挡 "+Order.coords(at));
    }
    BlockHitResult approach(BlockPos at,boolean top){
        if(++ticks>1600)throw new IllegalStateException("寻路超时 "+Order.coords(at));
        var hit=ray(p.getEyePosition(),at,top);
        if(hit!=null&&(!top||!p.getBoundingBox().intersects(new AABB(at.above())))){
            stop();path.clear();look(hit.getLocation());
            return ++settle>=4?hit:null;
        }
        settle=0;
        walk(at,top,false);return null;
    }
    void walk(BlockPos at,boolean top,boolean pickup){
        if(path.isEmpty())route(at,top,pickup);
        var next=path.getFirst();
        if(!ground(next)&&!next.equals(p.blockPosition()))throw new IllegalStateException("路径改变，停止行走");
        var goal=Vec3.atBottomCenterOf(next);
        if(goal.distanceTo(p.position())<0.24){
            path.remove();stop();return;
        }
        look(goal.add(0,p.getEyeHeight(),0));mc.options.keyUp.setDown(true);moving=true;
    }
}
