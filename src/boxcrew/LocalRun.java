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
    int scrolled;
    @Override boolean fastCraft(){return scroller;}
    @Override boolean fillRecipe(Planner.Step recipe){
        if(!scroller||!(mc.screen instanceof AbstractContainerScreen<?> screen)||screen.getMenu()!=menu)return false;
        var need=new HashMap<String,Integer>();
        for(var id:recipe.grid())if(!id.isEmpty())Planner.add(need,id,1);
        check(menu.getCarried().isEmpty(),"请先清空合成光标");
        for(int i=0;i<=9;i++)check(menu.getSlot(i).getItem().isEmpty(),"工作台非空，已停止");
        for(int i=0;i<36;i++){
            var stack=inv(i);
            if(stack.isEmpty())continue;
            var id=Catalog.id(stack);
            if(!need.containsKey(id))continue;
            if(i==0||i==7||i==8||!Catalog.plain(stack))return false;
            need.put(id,need.get(id)-stack.getCount());
        }
        check(need.values().stream().allMatch(n->n<=0),"背包原料不足");
        if(!ScrollCraft.fill(screen,recipe.grid()))return false;
        if(++scrolled==1)message("Item Scroller · 工作台逐份摆料");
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
