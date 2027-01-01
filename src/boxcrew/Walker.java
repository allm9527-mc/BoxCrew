package boxcrew;

import java.util.*;
import baritone.api.*;
import baritone.api.pathing.goals.*;
import baritone.api.process.ICustomGoalProcess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;

/** Baritone handles travel. The client validates the final face and reach before interacting. */
final class Walker {
    final Minecraft mc=Client.mc();
    final LocalPlayer p=mc.player;
    final Level level=mc.level;
    int ticks,settle;
    private Goal goal;
    private int started,attempts;
    private BlockPos last;
    private IBaritone bot;
    private final List<Runnable> restore=new ArrayList<>();
    <T> void guard(baritone.api.Settings.Setting<T> setting,T fixed){
        T saved=setting.value;
        setting.value=fixed;
        restore.add(()->{if(Objects.equals(setting.value,fixed))setting.value=saved;});
    }
    void start(Goal newGoal){
        bot=BaritoneAPI.getProvider().getPrimaryBaritone();
        var path=bot.getPathingBehavior();
        var proc=bot.getCustomGoalProcess();
        if(proc.isActive()||path.hasPath()||path.getInProgress().isPresent()||
            bot.getPathingControlManager().mostRecentInControl().filter(v->v.isActive()&&!v.isTemporary()).isPresent())
            throw new IllegalStateException("Baritone 正在执行其他任务，请先结束它");
        var s=BaritoneAPI.getSettings();
        guard(s.renderGoal,false);guard(s.renderPath,false);
        guard(s.allowBreak,false);guard(s.allowBreakAnyway,new ArrayList<>());
        guard(s.allowPlace,false);guard(s.allowParkour,false);guard(s.allowParkourPlace,false);
        guard(s.allowWaterBucketFall,false);guard(s.allowInventory,false);guard(s.autoTool,false);
        guard(s.disconnectOnArrival,false);guard(s.allowWalkOnMagmaBlocks,false);
        goal=newGoal;started=ticks;
        try{proc.setGoalAndPath(goal);}
        catch(RuntimeException|LinkageError e){stop();throw new IllegalStateException("Baritone 启动失败",e);}
    }
    void stop(){
        try{
            if(goal!=null){
                ICustomGoalProcess proc=bot.getCustomGoalProcess();
                if(proc.getGoal()==goal || (!proc.isActive() && bot.getPathingBehavior().getGoal()==goal)){
                    if(proc.isActive())proc.onLostControl();
                    if(bot.getPathingBehavior().getGoal()==goal)bot.getPathingBehavior().cancelEverything();
                }
            }
        }finally{
            goal=null;restore.forEach(Runnable::run);restore.clear();
        }
    }
    void reset(){stop();ticks=settle=attempts=0;last=null;}
    static boolean ground(Level level,BlockPos pos){
        if(!level.isLoaded(pos)||!level.getBlockState(pos).getCollisionShape(level,pos).isEmpty()
            ||!level.getBlockState(pos.above()).getCollisionShape(level,pos.above()).isEmpty()
            ||!level.getFluidState(pos).isEmpty()||!level.getFluidState(pos.above()).isEmpty())return false;
        var floor=level.getBlockState(pos.below());
        return floor.isFaceSturdy(level,pos.below(),Direction.UP) && floor.getBlock()!=Blocks.MAGMA_BLOCK
            && floor.getBlock()!=Blocks.CAMPFIRE&&floor.getBlock()!=Blocks.SOUL_CAMPFIRE
            && level.getBlockState(pos).getBlock()!=Blocks.FIRE && level.getBlockState(pos).getBlock()!=Blocks.SOUL_FIRE;
    }
    void look(Vec3 point){
        var d=point.subtract(p.getEyePosition());
        double yaw=Math.toDegrees(Math.atan2(-d.x,d.z));
        double pitch=-Math.toDegrees(Math.atan2(d.y,Math.hypot(d.x,d.z)));
        // Entity.turn takes mouse deltas in units of 0.15 degrees.
        p.turn(Math.IEEEremainder(yaw-p.getYRot(),360.0)/0.15,(pitch-p.getXRot())/0.15);
    }
    BlockHitResult ray(Vec3 from,BlockPos at,boolean top){
        Vec3 to=at.getCenter().add(0,top?0.49:0,0);
        if(from.distanceTo(to)>p.blockInteractionRange()-0.08)return null;
        var hit=level.clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,p));
        if(hit.getType()!=HitResult.Type.BLOCK||!hit.getBlockPos().equals(at)||(top&&hit.getDirection()!=Direction.UP))return null;
        return hit;
    }
    Goal stance(BlockPos at,boolean top,boolean pickup){
        if(pickup)return new GoalBlock(at);
        var goals=new ArrayList<Goal>();
        for(var q:BlockPos.betweenClosed(at.offset(-4,-5,-4),at.offset(4,3,4))){
            if((top && q.equals(at.above()))||q.equals(last)||!ground(level,q))continue;
            var eye=Vec3.atBottomCenterOf(q).add(0,p.getEyeHeight(),0);
            if(ray(eye,at,top)!=null)goals.add(new GoalBlock(q.getX(),q.getY(),q.getZ()));
        }
        if(goals.isEmpty())throw new IllegalStateException("找不到可交互站位 "+Order.coords(at));
        return new GoalComposite(goals.toArray(Goal[]::new));
    }
    BlockHitResult approach(BlockPos at,boolean top){
        if(++ticks>1600)throw new IllegalStateException("寻路超时 "+Order.coords(at));
        var hit=ray(p.getEyePosition(),at,top);
        if(hit!=null&&(!top||!p.getBoundingBox().intersects(new AABB(at.above())))){
            stop();look(hit.getLocation());
            return ++settle>=4?hit:null;
        }
        settle=0;
        walk(at,top,false);return null;
    }
    void walk(BlockPos at,boolean top,boolean pickup){
        if(pickup&&p.blockPosition().equals(at)){stop();return;}
        if(goal==null){
            if(++attempts>4)throw new IllegalStateException("Baritone 未能到达 "+Order.coords(at));
            start(stance(at,top,pickup));return;
        }
        var proc=bot.getCustomGoalProcess();
        if(proc.isActive() && proc.getGoal()!=goal)throw new IllegalStateException("Baritone 目标已切换");
        if(!proc.isActive()&&ticks-started>10){
            last=p.blockPosition().immutable();stop();
        }
    }
}
