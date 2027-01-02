package boxcrew;

import java.util.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.*;
import net.minecraft.world.phys.BlockHitResult;
import static boxcrew.Bridge.check;

final class LocalRun extends MenuRun {
    final Minecraft mc=Client.mc();
    final LocalPlayer self=mc.player;
    final Walker walker=new Walker();
    LocalRun(Order order,boolean execute,String padText) throws Exception {
        this(order,execute,padText,Set.of());
    }
    LocalRun(Order order,boolean execute,String padText,Set<BlockPos> reserved) throws Exception {
        super(Client.mc().player,order,execute,execute?Order.pos(padText):null,
            order.craft()?Catalog.local():new Planner.Book(),reserved);
        checkBaritone();
        // Fail before picking up stock, even if the first action uses a different slot.
        if(execute){requireBinding(0);requireBinding(8);}
        requireBinding(7);
        scan();
    }
    static void checkBaritone(){
        if(!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("baritone"))
            throw new IllegalStateException("当前账号需要 Baritone API Fabric 1.18.0");
        try {baritone.api.BaritoneAPI.getProvider().getPrimaryBaritone();}
        catch(LinkageError|RuntimeException e){throw new IllegalStateException("请安装 Baritone API 版并移除重复版本");}
    }
    KeyMapping binding(int slot){
        var opt=mc.options;
        var key=opt.keyHotbarSlots[slot];
        // Vanilla binds F3+1..4 to debug charts. These require a separate modifier.
        boolean shared=Arrays.stream(opt.keyMappings).anyMatch(other->other!=key&&key.same(other)
            &&other!=opt.keyDebugPofilingChart&&other!=opt.keyDebugFpsCharts
            &&other!=opt.keyDebugNetworkCharts&&other!=opt.keyDebugLightmapTexture);
        return key.isUnbound()||shared?null:key;
    }
    void requireBinding(int slot){
        check(binding(slot)!=null,"请给快捷栏第 "+(slot+1)+" 格设置独立按键");
    }
    // Let Minecraft process the hotbar binding. MenuRun waits for the selected slot.
    void chooseHotbar(int slot){
        if(mc.player!=self||mc.screen!=null||mc.getOverlay()!=null||self.isSpectator()||self.isCreative())return;
        var key=binding(slot);
        if(completed&&(key==null||mc.options.keyDebugModifier.isDown()))return;
        check(key!=null,"请给快捷栏第 "+(slot+1)+" 格设置独立按键");
        check(!mc.options.keyDebugModifier.isDown(),"请松开调试组合键");
        KeyMapping.click(net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.getBoundKeyOf(key));
    }
    void closeMenu(){self.closeContainer();}
    void resetPath(){walker.reset();}
    BlockHitResult approach(BlockPos at,boolean top){return walker.approach(at,top);}
    void walkToDrop(){walker.ticks++;walker.walk(pad,false,true);}
    void use(BlockHitResult hit){mc.gameMode.useItemOn(self,InteractionHand.MAIN_HAND,hit);}
    final boolean scroller=Client.cfg.scroller&&ScrollCraft.available();
    int scrolled,massCrafts,shiftCrafts,expected;
    int count(String id){
        int total=0;
        for(int i=0;i<36;i++)if(equal(inv(i),id))total+=inv(i).getCount();
        return total;
    }
    int room(String id){
        int n=0;
        for(int i=1;i<36;i++)if(i!=7&&i!=8&&(inv(i).isEmpty()||equal(inv(i),id)))
            n+=Catalog.limit(id)-inv(i).getCount();
        return n;
    }
    @Override boolean fillRecipe(Planner.Step recipe){
        if(!scroller||!(mc.screen instanceof AbstractContainerScreen<?> screen)||screen.getMenu()!=menu)return false;
        var need=new HashMap<String,Integer>();
        var stacks=new HashMap<String,Integer>();
        for(var id:recipe.grid())if(!id.isEmpty())Planner.add(need,id,1);
        check(menu.getCarried().isEmpty(),"请先清空合成光标");
        for(int i=0;i<=9;i++)check(menu.getSlot(i).getItem().isEmpty(),"工作台非空，已停止");
        for(int i=0;i<36;i++){
            var stack=inv(i);
            if(stack.isEmpty())continue;
            var id=Catalog.id(stack);
            if(!need.containsKey(id))continue;
            if(i==0||i==7||i==8||!Catalog.plain(stack))return false;
            Planner.add(stacks,id,1);
            need.put(id,need.get(id)-stack.getCount());
        }
        check(need.values().stream().allMatch(n->n<=0),"背包原料不足");
        var output=recipe.rule().output();
        int times=recipe.times()-cycle;
        int space=room(output);
        if(space<recipe.rule().count())return false;
        boolean mass=Planner.exactBatch(recipe,times,need,stacks,space);
        portion=mass?times:1;
        expected=count(output)+portion*recipe.rule().count();
        if(!ScrollCraft.fill(screen,recipe,mass)){portion=1;return false;}
        scrolled+=portion;
        if(mass){
            massCrafts++;
            message("Item Scroller · 整批快捷合成 "+output+" × "+portion*recipe.rule().count());
            // The mod may already have taken the result. Never re-submit the recipe.
            if(count(output)>expected-portion*recipe.rule().count()||menu.getSlot(0).getItem().isEmpty()&&gridEmpty()){
                verifying=true;wait=0;
            }
        }else if(scrolled==1)message("Item Scroller · 快捷摆料与 Shift 合成");
        return true;
    }
    boolean gridEmpty(){
        for(int i=1;i<=9;i++)if(!menu.getSlot(i).getItem().isEmpty())return false;
        return true;
    }
    @Override boolean quickResult(Planner.Step recipe){
        if(!scroller||!(mc.screen instanceof AbstractContainerScreen<?> screen)||screen.getMenu()!=menu)return false;
        var output=recipe.rule().output();
        int made=portion*recipe.rule().count();
        if(room(output)<made)return false;
        expected=count(output)+made;
        ScrollCraft.take(screen);
        shiftCrafts++;
        return true;
    }
    @Override boolean verifyResult(Planner.Step recipe){
        check(menu.getCarried().isEmpty(),"快捷合成后光标非空");
        String id=recipe.rule().output();
        int actual=count(id);
        check(actual<=expected,"成品超出预期，已停止");
        if(actual!=expected||!gridEmpty()||!menu.getSlot(0).getItem().isEmpty()){
            check(++wait<=60,"快捷合成数量不符 "+id+" · "+actual+" / "+expected);
            return false;
        }
        // Vanilla reverse quick-move visits the hotbar first. Free the reserved hand before continuing.
        for(int i:new int[]{7,0}){
            var stack=inv(i);
            if(stack.isEmpty()||i==0&&validHand(stack))continue;
            check(equal(stack,id),"预留快捷栏已变化");
            var to=spare(stack,1);
            if(to.getItem().isEmpty()){
                input(menu,to.index,i,ContainerInput.SWAP);
                check(inv(i).isEmpty()&&equal(to.getItem(),id)&&count(id)==expected,"快捷栏归位失败");
                quickMoves++;
            }else{
                move(playerSlot(i),to,Math.min(stack.getCount(),to.getMaxStackSize(stack)-to.getItem().getCount()));
                return false;
            }
        }
        check(Catalog.emptyBox(inv(8)),"预留空盒已变化");
        return true;
    }
    void input(AbstractContainerMenu m,int index,int button,ContainerInput action){
        if(scroller&&m instanceof CraftingMenu&&mc.screen instanceof AbstractContainerScreen<?> screen&&screen.getMenu()==m){
            ScrollCraft.click(screen,index,button,action);return;
        }
        mc.gameMode.handleContainerInput(m.containerId,index,button,action,self);
    }
    void dig(BlockHitResult hit,boolean start){
        if(start)mc.gameMode.startDestroyBlock(pad,hit.getDirection());
        else mc.gameMode.continueDestroyBlock(pad,hit.getDirection());
    }
    void stopDig(){if(mc.gameMode!=null)mc.gameMode.stopDestroyBlock();}
    @Override List<ItemStack> contents(ItemStack box){return BoxView.contents(box);}
    void validatePlayer(){
        check(!BoxView.busy(),"Better Shulker HUD 正在取放，请先完成该操作");
        check(mc.player==self&&mc.level==level&&mc.gameMode!=null,"玩家状态改变");
        check(mc.screen==null||mc.screen instanceof AbstractContainerScreen<?>,"打开其他界面");
        check(!digging||mc.screen==null,"回收时打开了界面");
        if(menu!=null)check(mc.screen instanceof AbstractContainerScreen<?> screen&&screen.getMenu()==menu,"操作界面已变更");
    }
    void orderSources(List<BlockPos> sources){
        int hints=ChestHints.order(level,sources,remaining.keySet());
        if(hints>0)message("ChestTracker 标出 "+hints+" 个候选箱 · 将实际开箱核实");
    }
    String activity="已接单";
    void message(String s){activity=s.lines().findFirst().orElse("");Client.message(s);}
    void report(Map<String,Integer> stock,int containers,int boxes){
        ContextData.inventory(order.area(),stock,containers,boxes,packed);
    }
}
