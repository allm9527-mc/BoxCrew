package boxcrew;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import static boxcrew.Bridge.check;

/** One tick-driven executor for the signed-in player. All inventory changes go through normal menus. */
final class LocalRun {
    interface Job {boolean advance();}
    record Snapshot(Map<String,Integer> items,int boxes){}
    final Minecraft mc=Client.mc();
    final LocalPlayer p=mc.player;
    final Level level=mc.level;
    final Walker walker=new Walker();
    final Order order;
    final boolean execute;
    final BlockPos pad;
    final int original=p.getInventory().getSelectedSlot();
    final Deque<Job> queue=new ArrayDeque<>();
    final Map<BlockPos,Snapshot> seen=new LinkedHashMap<>();
    final Map<String,Integer> remaining;
    final Planner planner;
    AbstractContainerMenu menu;
    Planner.Batch batch;
    Map<String,Integer> take,load;
    int delay,trips,turn,step,cycle,slot,wait,boxSlot=-1;
    boolean digging;
    Block shell;
    Transfer transfer;
    ItemStack shipment;
    int boxCountBefore;

    LocalRun(Order order,boolean execute,String padText) throws Exception {
        this.order=order;this.execute=execute;
        if(!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("baritone"))
            throw new IllegalStateException("当前账号需要 Baritone API Fabric 1.18.0");
        try {baritone.api.BaritoneAPI.getProvider().getPrimaryBaritone();}
        catch(LinkageError|RuntimeException e){throw new IllegalStateException("请安装 Baritone API 版并移除重复版本");}
        check(!p.isSpectator(),"旁观模式无法执行");
        pad=execute?Order.pos(padText):null;
        if(execute){
            check(!p.isCreative(),"当前账号请使用生存模式");
            check(p.getOffhandItem().isEmpty(),"请清空副手");
            tool();
            for(int i=1;i<36;i++)check(inv(i).isEmpty(),"快捷栏第 1 格放镐，清空其他背包格");
            checkPad();
            if(order.craft())check(level.getBlockState(order.station()).getBlock()==Blocks.CRAFTING_TABLE,"工作台坐标错误");
            if(order.target()!=null){
                var e=level.getBlockEntity(order.target());
                check(e instanceof BarrelBlockEntity||e instanceof ChestBlockEntity,"收货点需为普通箱子或木桶");
            }
        }else{
            check(p.getOffhandItem().isEmpty()&&inv(7).isEmpty(),"盘点前请清空副手和快捷栏第 8 格");
        }
        remaining=new LinkedHashMap<>(order.demand());
        planner=new Planner(order.craft()?Catalog.local():new Planner.Book(),Catalog::limit);
        scan();
    }

    ItemStack inv(int index){return p.getInventory().getItem(index);}
    void select(int i){p.getInventory().setSelectedSlot(i);}
    void tool(){check(inv(0).is(ItemTags.PICKAXES)&&inv(0).getMaxDamage()-inv(0).getDamageValue()>1,"第 1 格需要耐久足够的镐");}
    void checkPad(){
        Order.loaded(level,pad);
        check(level.isEmptyBlock(pad)&&level.isEmptyBlock(pad.above())&&level.getBlockEntity(pad.below())==null
            && level.getBlockState(pad.below()).isCollisionShapeFullBlock(level,pad.below()),"放置位应在实心地板上，上方两格为空");
    }
    void end(){
        walker.reset();
        if(mc.player==p)select(original);
        if(digging&&mc.gameMode!=null)mc.gameMode.stopDestroyBlock();
    }
    boolean tick(){
        check(mc.player==p&&mc.level==level&&p.isAlive()&&!p.isSpectator()&&!p.isPassenger(),"玩家状态改变");
        if(mc.screen!=null&&!(mc.screen instanceof AbstractContainerScreen<?>))throw new IllegalStateException("打开其他界面");
        if(digging&&mc.screen!=null)throw new IllegalStateException("回收时打开了界面");
        if(menu!=null)check(p.containerMenu==menu&&mc.screen instanceof AbstractContainerScreen<?> screen&&screen.getMenu()==menu,"容器已改变");
        if(delay>0){delay--;return false;}
        if(transfer!=null){if(transfer.advance())transfer=null;return false;}
        if(queue.isEmpty())return true;
        if(queue.getFirst().advance())queue.removeFirst();
        return queue.isEmpty();
    }
    void once(Runnable action){queue.add(()->{action.run();return true;});}
    void interact(BlockPos pos,boolean craft,Job job){
        queue.add(new Job(){
            int age;
            public boolean advance(){
                if(age==0){
                    check(p.containerMenu==p.inventoryMenu&&mc.screen==null,"出现额外容器界面");
                    check(inv(7).isEmpty()&&p.getOffhandItem().isEmpty(),"请保持第 8 格及副手为空");
                    select(7);
                    var hit=walker.approach(pos,false);
                    if(hit==null)return false;
                    walker.reset();
                    mc.gameMode.useItemOn(p,InteractionHand.MAIN_HAND,hit);
                    age++;return false;
                }
                if(++age>100)throw new IllegalStateException("无法打开容器 "+Order.coords(pos));
                if(p.containerMenu==p.inventoryMenu)return false;
                menu=p.containerMenu;
                var be=level.getBlockEntity(pos);
                if(craft)check(menu instanceof CraftingMenu,"预期工作台");
                else if(be instanceof ShulkerBoxBlockEntity)check(menu instanceof ShulkerBoxMenu,"预期潜影盒");
                else if(be instanceof BarrelBlockEntity||be instanceof ChestBlockEntity)check(menu instanceof ChestMenu,"预期普通箱子");
                else check(order.machines()&&(menu instanceof HopperMenu||menu instanceof DispenserMenu||
                    menu instanceof AbstractFurnaceMenu||menu instanceof BrewingStandMenu||menu instanceof CrafterMenu),"不支持的设备界面 "+Order.coords(pos));
                delay=10;return true;
            }
        });
        queue.add(job);
        once(()->{
            check(menu.getCarried().isEmpty(),"光标有物品");
            p.closeContainer();menu=null;delay=4;
        });
    }

    List<Slot> storage(){
        return menu.slots.stream().filter(s->s.container!=p.getInventory()).toList();
    }
    Snapshot snapshot(){
        int boxes=0;var items=new LinkedHashMap<String,Integer>();
        for(var s:storage()){
            ItemStack stack=s.getItem();
            if(!s.mayPickup(p))continue;
            if(Catalog.emptyBox(stack))boxes++;
            else if(Catalog.plain(stack)&&Catalog.limit(Catalog.id(stack))>0)
                Planner.add(items,Catalog.id(stack),stack.getCount());
        }
        return new Snapshot(items,boxes);
    }
    Slot playerSlot(int index){return menu.getSlot(menu.findSlot(p.getInventory(),index).orElseThrow());}
    Slot playerMatch(Predicate<ItemStack> test){
        for(int i=1;i<36;i++)if(i!=7&&i!=8&&test.test(inv(i)))return playerSlot(i);
        return null;
    }
    Slot spare(ItemStack s,int min){
        var matching=playerMatch(x->ItemStack.isSameItemSameComponents(s,x)&&x.getMaxStackSize()-x.getCount()>=min);
        if(matching!=null)return matching;
        var empty=playerMatch(ItemStack::isEmpty);
        check(empty!=null,"背包空间不足，已停止并保留物品");return empty;
    }
    static boolean equal(ItemStack s,String id){return Catalog.plain(s)&&Catalog.id(s).equals(id);}
    void click(Slot s,int button){
        mc.gameMode.handleContainerInput(menu.containerId,s.index,button,ContainerInput.PICKUP,p);
        delay=1;
    }
    // Cursor stays in the same menu. Right clicks split exact quantities; no quick-move or drop.
    final class Transfer {
        final Slot from,to;
        final ItemStack piece;
        final int initial,amount;
        int put;
        boolean returned;
        Transfer(Slot from,Slot to,int n){
            check(menu.getCarried().isEmpty()&&from.mayPickup(p)&&from.getItem().getCount()>=n&&n>0,"源物品已改变");
            this.from=from;this.to=to;amount=n;piece=from.getItem().copy();initial=to.getItem().getCount();
            check(to.mayPlace(piece)&&(initial==0||ItemStack.isSameItemSameComponents(piece,to.getItem()))
                &&initial+n<=to.getMaxStackSize(piece),"目标格已改变");
            click(from,0);
        }
        boolean advance(){
            ItemStack cur=menu.getCarried();
            if(put>0)check(ItemStack.isSameItemSameComponents(to.getItem(),piece)&&to.getItem().getCount()==initial+put,"服务器未确认移入物品");
            if(returned||put==piece.getCount()){
                check(cur.isEmpty(),"光标未清空，已暂停");return true;
            }
            check(ItemStack.isSameItemSameComponents(cur,piece)&&cur.getCount()==piece.getCount()-put,"物品同步不一致");
            if(put==amount){
                check(from.getItem().isEmpty()&&from.mayPlace(cur),"不能退回拆分余量");
                click(from,0);returned=true;
            }else if(cur.getCount()==amount-put){
                click(to,0);put=amount;
            }else{click(to,1);put++;}
            return false;
        }
    }
    void move(Slot from,Slot to,int n){transfer=new Transfer(from,to,n);}
    void scan(){
        seen.clear();
        var sources=order.sources(level,true);
        check(!sources.isEmpty(),"仓区没有可识别的容器");
        sources.sort(Comparator.comparingDouble(pos->p.distanceToSqr(pos.getCenter())));
        int hints=ChestHints.order(level,sources,remaining.keySet());
        if(hints>0)Client.message("ChestTracker 标出 "+hints+" 个候选箱 · 将实际开箱核实");
        for(var pos:sources){
            interact(pos,false,()->{seen.put(pos,snapshot());Client.status="盘点 "+seen.size()+" / "+sources.size();return true;});
        }
        once(this::planNext);
    }
    void planNext(){
        var stock=new LinkedHashMap<String,Integer>();int boxes=0;
        for(var s:seen.values()){
            boxes+=s.boxes;s.items.forEach((k,v)->Planner.add(stock,k,v));
        }
        ContextData.inventory(order.area(),stock,seen.size(),boxes);
        var pocket=new HashMap<String,Integer>();
        int free=0;
        if(execute)for(int i=1;i<36;i++){
            if(i==7||i==8)continue;
            var stack=inv(i);
            if(stack.isEmpty())free++;
            else if(Catalog.plain(stack)&&!Catalog.box(stack)){
                Planner.add(pocket,Catalog.id(stack),stack.getCount());
                Planner.add(stock,Catalog.id(stack),stack.getCount());
            }
        }
        int cap=execute?Math.min(27,Math.max(1,free-3)):27;
        int perItem=64;
        do{
            Map<String,Integer> need=remaining;
            if(cap==1&&perItem<64){
                need=new LinkedHashMap<>();
                for(var e:remaining.entrySet())need.put(e.getKey(),Math.min(perItem,e.getValue()));
            }
            batch=planner.next(need,stock,cap,order.craft());
            take=new LinkedHashMap<>(batch.take);
            pocket.forEach((k,v)->Planner.add(take,k,-Math.min(v,take.getOrDefault(k,0))));
            long input=take.entrySet().stream().mapToLong(e->(e.getValue()+Catalog.limit(e.getKey())-1)/Catalog.limit(e.getKey())).sum();
            if(!execute||input+batch.craftTotals().size()+1<=free)break;
            if(cap==1&&perItem>1)perItem/=2;
            else cap/=2;
        }while(cap>0);
        var info=Bridge.summary(seen.size(),0,boxes,remaining,stock,batch,planner,order.craft());
        if(!execute){Client.message(info);return;}
        if(cap<1||boxes<1||batch.cargo.isEmpty()){
            Client.message("未全部完成 · "+(cap<1?"背包空间不足":boxes<1?"缺空潜影盒":"缺料")+" · 已交付 "+trips+" 盒\n"+info);return;
        }
        checkPad();tool();
        Client.message("第 "+(trips+1)+" 盒 · 取料 "+batch.slots+" 格\n"+info);
        load=new LinkedHashMap<>(batch.cargo);
        boolean found=false;
        for(var e:seen.entrySet()){
            boolean getBox=!found && e.getValue().boxes>0;
            if(getBox)found=true;
            if(getBox||!Collections.disjoint(e.getValue().items.keySet(),take.keySet()))
                interact(e.getKey(),false,()->grab(getBox));
        }
        once(()->check(take.isEmpty()&&Catalog.emptyBox(inv(8)),"货架库存改变，请重新盘点"));
        if(!batch.steps.isEmpty()){
            step=cycle=slot=wait=0;
            interact(order.station(),true,this::craft);
        }
        once(()->{wait=0;turn=0;});
        queue.add(this::place);
        interact(pad,false,this::fill);
        once(()->{wait=0;turn=0;boxCountBefore=matchingBoxes();});
        queue.add(this::mine);
        queue.add(this::pickup);
        if(order.target()!=null)interact(order.target(),false,this::unload);
        once(()->{
            batch.cargo.forEach((k,v)->Planner.add(remaining,k,-v));trips++;
            boxSlot=-1;shipment=null;
            if(remaining.isEmpty())Client.message("任务完成 · 已交付 "+trips+" 盒，合成余料留在背包");
            else scan();
        });
    }
    boolean grab(boolean getBox){
        for(var s:storage()){
            var item=s.getItem();
            if(getBox&&inv(8).isEmpty()&&Catalog.emptyBox(item)){
                move(s,playerSlot(8),1);return false;
            }
            if(!Catalog.plain(item))continue;
            var id=Catalog.id(item);
            int n=Math.min(item.getCount(),take.getOrDefault(id,0));
            if(n==0)continue;
            var to=spare(item,1);
            n=Math.min(n,to.getMaxStackSize(item)-to.getItem().getCount());
            if(n<item.getCount()&&!s.mayPlace(item))throw new IllegalStateException("设备输出格不能拆分，请改用普通箱子");
            move(s,to,n);Planner.add(take,id,-n);return false;
        }
        return true;
    }
    boolean craft(){
        if(step>=batch.steps.size())return true;
        var s=batch.steps.get(step);
        while(slot<9){
            String id=s.grid().get(slot);
            var cell=menu.getSlot(1+slot++);
            check(cell.getItem().isEmpty(),"合成格非空，已停止");
            if(id.isEmpty())continue;
            var src=playerMatch(i->equal(i,id));
            check(src!=null,"背包缺少 "+id);
            move(src,cell,1);return false;
        }
        Slot out=menu.getSlot(0);
        if(!equal(out.getItem(),s.rule().output())||out.getItem().getCount()!=s.rule().count()){
            check(++wait<=60,"服务器配方不匹配 "+s.rule().output());return false;
        }
        move(out,spare(out.getItem(),s.rule().count()),s.rule().count());
        wait=slot=0;
        if(++cycle==s.times()){cycle=0;step++;}
        return false;
    }
    boolean place(){
        if(turn==0){
            checkPad();select(8);
            check(Catalog.emptyBox(inv(8)),"未取得空盒");
            var hit=walker.approach(pad.below(),true);
            if(hit==null)return false;
            walker.reset();shell=((BlockItem)inv(8).getItem()).getBlock();
            mc.gameMode.useItemOn(p,InteractionHand.MAIN_HAND,hit);
            turn=1;delay=8;return false;
        }
        check(++wait<60,"无法放置空盒");
        return level.getBlockState(pad).getBlock()==shell&&inv(8).isEmpty();
    }
    boolean fill(){
        check(level.getBlockState(pad).getBlock()==shell,"装盒位方块已改变");
        if(load.equals(batch.cargo))check(storage().stream().allMatch(s->s.getItem().isEmpty()),"装盒位不是空盒");
        if(load.isEmpty()){
            check(snapshot().items.equals(batch.cargo),"装盒复核失败");return true;
        }
        var id=load.keySet().iterator().next();
        Slot src=playerMatch(i->equal(i,id));
        check(src!=null,"缺少待装成品 "+id);
        var item=src.getItem();
        Slot dst=storage().stream().filter(s->equal(s.getItem(),id)&&s.getItem().getCount()<item.getMaxStackSize())
            .findFirst().orElseGet(()->storage().stream().filter(s->s.getItem().isEmpty()).findFirst().orElseThrow());
        int n=Math.min(load.get(id),Math.min(item.getCount(),item.getMaxStackSize()-dst.getItem().getCount()));
        move(src,dst,n);Planner.add(load,id,-n);return false;
    }
    boolean mine(){
        if(turn>0&&level.isEmptyBlock(pad)){
            walker.reset();mc.gameMode.stopDestroyBlock();digging=false;wait=0;delay=6;return true;
        }
        check(level.getBlockState(pad).getBlock()==shell,"只允许回收本次放置的盒子");
        check(++wait<300,"回收超时 "+Order.coords(pad));tool();select(0);
        var hit=walker.approach(pad,false);
        if(hit==null)return false;
        if(turn++==0){digging=true;mc.gameMode.startDestroyBlock(pad,hit.getDirection());}
        else mc.gameMode.continueDestroyBlock(pad,hit.getDirection());
        return false;
    }
    boolean matchesCargo(ItemStack stack){
        if(!Catalog.box(stack)||((BlockItem)stack.getItem()).getBlock()!=shell)return false;
        var got=new HashMap<String,Integer>();
        stack.getOrDefault(DataComponents.CONTAINER,ItemContainerContents.EMPTY).nonEmptyItemCopyStream()
            .forEach(i->Planner.add(got,Catalog.id(i),i.getCount()));
        return got.equals(batch.cargo);
    }
    int matchingBoxes(){
        int count=0;for(int i=1;i<36;i++)if(matchesCargo(inv(i)))count++;return count;
    }
    boolean pickup(){
        check(++wait<180,"没有拾取到本批潜影盒，请检查 "+Order.coords(pad));
        if(matchingBoxes()<=boxCountBefore){
            if(wait>10){walker.ticks++;walker.walk(pad,false,true);}
            return false;
        }
        walker.reset();
        for(int i=1;i<36;i++)if(matchesCargo(inv(i))){
            if(boxSlot<0||i==7||i==8)boxSlot=i;
        }
        check(boxSlot>0,"找不到已装盒物品");
        if(boxSlot==7||boxSlot==8){
            int spare=-1;
            for(int i=9;i<36;i++)if(inv(i).isEmpty()){spare=i;break;}
            check(spare>=0,"潜影盒已到背包，请腾出第 8、9 格后继续");
            var invMenu=p.inventoryMenu;
            check(p.containerMenu==invMenu&&invMenu.getCarried().isEmpty(),"请关闭界面并清空光标");
            int idx=invMenu.findSlot(p.getInventory(),spare).orElseThrow();
            mc.gameMode.handleContainerInput(invMenu.containerId,idx,boxSlot,ContainerInput.SWAP,p);
            check(matchesCargo(inv(spare))&&inv(boxSlot).isEmpty(),"换位失败，请检查背包");
            boxSlot=spare;delay=5;
        }
        shipment=inv(boxSlot).copy();
        return true;
    }
    boolean unload(){
        if(shipment==null)return true;
        check(menu instanceof ChestMenu,"收货箱类型不正确");
        check(ItemStack.matches(inv(boxSlot),shipment),"背包内的盒子已改变");
        var dst=storage().stream().filter(s->s.getItem().isEmpty()&&s.mayPlace(shipment)).findFirst();
        if(dst.isEmpty()){
            if(++wait%100==1)Client.message("收货箱已满，等待空位 · F8 停止");
            return false;
        }
        move(playerSlot(boxSlot),dst.get(),1);shipment=null;return false;
    }
}
