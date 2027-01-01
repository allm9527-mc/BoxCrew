package boxcrew;

import carpet.patches.EntityPlayerMPFake;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.*;
import static boxcrew.Bridge.check;

final class FakeRun extends MenuRun {
    final EntityPlayerMPFake bot;
    final ServerPlayer owner;
    final BotPath path;
    final Consumer<String> event;
    final ServerLevel world;
    Direction face;
    BlockEntity placed;
    float damage;
    int pickupBefore=-1,throwAge;
    FakeRun(ServerPlayer owner,EntityPlayerMPFake bot,Order o,boolean execute,BlockPos pad,Set<BlockPos> reserved,Consumer<String> event){
        super(bot,o,execute,pad,Bridge.recipes(bot.level(),o.craft()),reserved);
        this.owner=owner;this.bot=bot;this.event=event;world=bot.level();path=new BotPath(owner,bot);
        check(bot.gameMode.isSurvival()&&bot.containerMenu==bot.inventoryMenu,"假人应在生存模式并关闭其他容器");
        scan();
    }
    void validatePlayer(){
        check(!bot.isRemoved()&&bot.gameMode.isSurvival()&&world==owner.level(),"假人已离开或不再处于生存模式");
    }
    void chooseHotbar(int slot){path.keys.setSlot(slot+1);}
    void closeMenu(){bot.closeContainer();}
    void resetPath(){path.reset();}
    BlockHitResult approach(BlockPos pos,boolean top){return path.approach(pos,top);}
    void walkToDrop(){path.walk(pad,false,true);}
    void allowed(BlockPos pos){
        check(owner.mayInteract(world,pos)&&bot.mayInteract(world,pos)&&bot.isWithinBlockInteractionRange(pos,0),"交互被拒绝或超距 "+Order.coords(pos));
    }
    void use(BlockHitResult hit){
        var at=hit.getBlockPos();allowed(at);
        boolean placing=execute&&at.equals(pad.below())&&Catalog.emptyBox(bot.getMainHandItem());
        if(placing)allowed(pad);
        var outcome=bot.gameMode.useItemOn(bot,world,bot.getMainHandItem(),InteractionHand.MAIN_HAND,hit);
        check(outcome.consumesAction(),"原版交互被拒绝 "+Order.coords(at));
        bot.swing(InteractionHand.MAIN_HAND);
        if(placing)placed=world.getBlockEntity(pad);
    }
    void input(AbstractContainerMenu m,int index,int button,ContainerInput action){
        check(bot.containerMenu==m&&m.stillValid(bot)&&m.isValidSlotIndex(index),"原版菜单已失效");
        m.clicked(index,button,action,bot);
        m.broadcastChanges();delay=0;
    }
    void dig(BlockHitResult hit,boolean start){
        allowed(pad);
        check(placed!=null&&placed==world.getBlockEntity(pad),"装盒位已更换，禁止开采");
        if(start){
            face=hit.getDirection();damage=0;
            bot.gameMode.handleBlockBreakAction(pad,Action.START_DESTROY_BLOCK,face,world.getMaxY()+1,0);
        }
        bot.swing(InteractionHand.MAIN_HAND);
        if(!world.isEmptyBlock(pad)&&damage<1){
            damage+=world.getBlockState(pad).getDestroyProgress(bot,world,pad);
            if(damage>=1)bot.gameMode.handleBlockBreakAction(pad,Action.STOP_DESTROY_BLOCK,face,world.getMaxY()+1,0);
        }
    }
    void stopDig(){
        if(face!=null&&placed!=null&&placed==world.getBlockEntity(pad))
            bot.gameMode.handleBlockBreakAction(pad,Action.ABORT_DESTROY_BLOCK,face,world.getMaxY()+1,0);
    }
    void message(String msg){event.accept(msg);}
    void report(Map<String,Integer> stock,int containers,int boxes){
        if(!execute)Bridge.remember(owner,order,stock,containers,boxes,packed);
    }
    int received(){
        int n=0;
        for(int i=0;i<36;i++)if(ItemStack.matches(shipment,owner.getInventory().getItem(i)))n++;
        return n;
    }
    boolean handoff(){
        if(pickupBefore>=0){
            if(received()>pickupBefore){pickupBefore=-1;return true;}
            check(++throwAge<120,"已抛出盒子，未确认收货。请检查收货人脚下，禁止重复投递");return false;
        }
        if(bot.distanceToSqr(owner)>3.61||!bot.hasLineOfSight(owner)){
            var at=owner.blockPosition();
            for(var d:Direction.Plane.HORIZONTAL)if(BotPath.floor(world,at.relative(d))){
                path.walk(at.relative(d),false,true);return false;
            }
            throw new IllegalStateException("收货人旁无安全站位");
        }
        path.reset();
        if(owner.getInventory().getFreeSlot()<0){
            if(++wait%100==1)message("收货空间不足，等待空位");return false;
        }
        check(ItemStack.matches(inv(boxSlot),shipment),"待交付物品已变动");
        path.keys.lookAt(owner.position().add(0,0.3,0));
        pickupBefore=received();throwAge=0;
        int idx=bot.inventoryMenu.findSlot(bot.getInventory(),boxSlot).orElseThrow();
        input(bot.inventoryMenu,idx,1,ContainerInput.THROW);
        check(inv(boxSlot).isEmpty(),"交付被拒绝");
        return false;
    }
}
