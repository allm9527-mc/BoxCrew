package boxcrew;

import java.util.*;
import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.data.Color4f;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.*;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.*;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

final class Stations implements IRenderer {
    static final Stations INSTANCE=new Stations();
    private static final Color4f MINT=new Color4f(0.20f,1.0f,0.7f,1f);
    private volatile BlockPos visible;
    static List<BlockPos> find(){
        Client.world();
        var mc=Client.mc();
        var level=mc.level;
        var origin=mc.player.blockPosition();
        var output=new ArrayList<BlockPos>();
        for(var pos:BlockPos.betweenClosed(origin.offset(-16,-6,-16),origin.offset(16,6,16))){
            if(!level.isLoaded(pos)||level.getBlockState(pos).getBlock()!=Blocks.CRAFTING_TABLE)continue;
            for(Direction d:Direction.Plane.HORIZONTAL){
                var feet=pos.relative(d);
                if(Walker.ground(level,feet)||Walker.ground(level,feet.below())||Walker.ground(level,feet.above())){
                    output.add(pos.immutable());break;
                }
            }
        }
        output.sort(Comparator.comparingDouble(p->p.distSqr(origin)));
        return output;
    }
    static Order scope(Settings cfg,Map<String,Integer> items){
        var pos=Client.mc().player.blockPosition();
        String pair=(pos.getX()>>4)+" "+(pos.getZ()>>4);
        String area=cfg.area.isBlank()?pair+" "+pair:cfg.area.trim();
        String table=cfg.table.trim();
        if(table.isBlank()&&(cfg.craft||cfg.bridge)){
            var choices=find();
            if(choices.isEmpty())throw new IllegalArgumentException("附近找不到工作台，请设置工作台坐标");
            table=Order.coords(choices.getFirst());
        }
        var order=new Order(area,table,cfg.dest.trim(),cfg.workers(),cfg.craft,cfg.machines,items);
        order.validateScope();
        if(!items.isEmpty())order.validateItems();
        return order;
    }
    static String pad(Settings cfg,Order order){
        if(!cfg.pad.isBlank())return Order.coords(Order.pos(cfg.pad));
        var m=Client.mc();var l=m.level;
        var origin=order.table().isBlank()?m.player.blockPosition():order.station();
        for(int r=2;r<=5;r++)for(var pos:BlockPos.betweenClosed(origin.offset(-r,0,-r),origin.offset(r,0,r))){
            if(Math.max(Math.abs(origin.getX()-pos.getX()),Math.abs(origin.getZ()-pos.getZ()))!=r)continue;
            if(Walker.ground(l,pos)&&l.isEmptyBlock(pos)&&l.isEmptyBlock(pos.above())&&l.getBlockEntity(pos.below())==null
                &&l.getBlockState(pos.below()).isCollisionShapeFullBlock(l,pos.below())&&MenuRun.pickupClear(m.player,pos)
                &&m.player.blockPosition().distSqr(pos)>1)return Order.coords(pos);
        }
        throw new IllegalArgumentException("未找到放盒空位，请在仓库坐标页指定");
    }
    static BlockPos lookedAt(boolean above){
        Client.world();
        if(Client.mc().hitResult instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK)
            return above?hit.getBlockPos().relative(hit.getDirection()):hit.getBlockPos();
        throw new IllegalArgumentException("请先将准星对准目标方块，再按 F7");
    }
    static void update(Minecraft mc){
        if(!Client.cfg.highlight||mc.level==null||mc.player==null){INSTANCE.visible=null;return;}
        try{
            var table=Order.pos(Client.cfg.table);
            INSTANCE.visible=mc.player.blockPosition().distSqr(table)<=96*96 &&
                mc.level.isLoaded(table)&&mc.level.getBlockState(table).getBlock()==Blocks.CRAFTING_TABLE?table:null;
        }catch(RuntimeException bad){INSTANCE.visible=null;}
    }
    @Override public void onRenderWorldLast(RenderTarget target, Matrix4fc matrix, CameraRenderState camera,
           Frustum frustum, RenderBuffers buffers, GpuBufferSlice fog, Vector4f color, ProfilerFiller profiler){
        var p=visible;
        if(p!=null)RenderUtils.renderBlockOutline(p,0.006f,3f,MINT,true);
    }
    static void clear(){INSTANCE.visible=null;}
}
