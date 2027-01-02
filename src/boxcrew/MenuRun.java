package boxcrew;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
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

/** Shared survival actions. Only vanilla menu clicks, use, break and pickup move items. */
abstract class MenuRun {
    interface Job {boolean advance();}
    record Snapshot(Map<String,Integer> items,Map<String,Integer> shells){}
    final Player p;
    final Level level;
    final int original;
    final Set<BlockPos> excluded;
    boolean collected,completed;
    String result="";
    abstract void resetPath();
    abstract void closeMenu();
    abstract BlockHitResult approach(BlockPos pos,boolean top);
    abstract void walkToDrop();
    abstract void use(BlockHitResult hit);
    abstract void input(AbstractContainerMenu container,int index,int button,ContainerInput action);
    abstract void dig(BlockHitResult hit,boolean start);
    abstract void stopDig();
    abstract void validatePlayer();
    abstract void message(String s);
    void report(Map<String,Integer> stock,int containers,int boxes){}
    List<ItemStack> contents(ItemStack box){return Catalog.boxContents(box);}
    final Map<String,Integer> packed=new TreeMap<>();
    final StringBuilder locations=new StringBuilder();
    int filledBoxes;
    void inspectBox(BlockPos pos,Slot slot){
        var items=new LinkedHashMap<String,Integer>();
        for(var item:contents(slot.getItem())){
            if(!item.isEmpty())Planner.add(items,Catalog.id(item),item.getCount());
        }
        if(items.isEmpty())return;
        filledBoxes++;
        items.forEach((id,n)->Planner.add(packed,id,n));
        if(locations.length()<12000)locations.append(Order.coords(pos)).append(" · 槽 ")
            .append(slot.getContainerSlot()+1).append("  ").append(items.toString().replace("minecraft:","")).append('\n');
    }
    void orderSources(List<BlockPos> sources){}
    boolean handoff(){return true;}
    final Order order;
    final boolean execute;
    final BlockPos pad;
    String shellId;
    // One shipment may need several trips to the shelves. Reserve finished goods until delivery.
    final Map<String,Integer> staged=new LinkedHashMap<>();
    int refills;
    int stagedSlots(){
        int slots=0;
        for(var e:staged.entrySet())slots+=Math.ceilDiv(e.getValue(),Catalog.limit(e.getKey()));
        return slots;
    }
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
    Job transfer;
    int quickMoves;
    boolean burst;
    ItemStack shipment;
    int boxCountBefore;

    MenuRun(Player player,Order order,boolean execute,BlockPos pos,Planner.Book book,Set<BlockPos> excluded){
        this.order=order;this.execute=execute;this.excluded=Set.copyOf(excluded);
        p=player;level=p.level();original=p.getInventory().getSelectedSlot();
        check(!p.isSpectator(),"旁观模式无法执行");
        pad=execute?Objects.requireNonNull(pos):null;
        if(execute){
            check(!p.isCreative(),"当前账号请使用生存模式");
            check(p.containerMenu==p.inventoryMenu&&p.inventoryMenu.getCarried().isEmpty(),"请关闭容器并清空光标");
            check(p.getOffhandItem().isEmpty(),"请清空副手");
            tool();
            for(int i=1;i<36;i++)check(inv(i).isEmpty(),"第 1 格可留空或放镐，请清空其余背包格");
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
        planner=new Planner(book,Catalog::limit);
    }

    ItemStack inv(int index){return p.getInventory().getItem(index);}
    abstract void chooseHotbar(int slot);
    int selectionWait;
    boolean select(int slot){
        if(p.getInventory().getSelectedSlot()==slot){selectionWait=0;return true;}
        if(selectionWait++==0)chooseHotbar(slot);
        check(selectionWait<20,"切换快捷栏超时，已停止");
        return false;
    }
    static boolean validHand(ItemStack held){
        return held.isEmpty()||held.is(ItemTags.PICKAXES)&&held.getMaxDamage()-held.getDamageValue()>1;
    }
    void tool(){check(validHand(inv(0)),"快捷栏第 1 格请留空或放耐久足够的镐");}
    void checkPad(){
        Order.loaded(level,pad);
        check(level.isEmptyBlock(pad)&&level.isEmptyBlock(pad.above())&&level.getBlockEntity(pad.below())==null
            && level.getBlockState(pad.below()).isCollisionShapeFullBlock(level,pad.below()),"放置位应在实心地板上，上方两格为空");
    }
    void end(){
        resetPath();
        if(digging)stopDig();
        if(p.containerMenu==menu&&menu!=null)closeMenu();
        if(completed&&p.isAlive()&&p.getInventory().getSelectedSlot()!=original)chooseHotbar(original);
    }
    boolean tick(){
        check(p.level()==level&&p.isAlive()&&!p.isSpectator()&&!p.isPassenger()&&(!execute||!p.isCreative()),"玩家状态改变");
        validatePlayer();
        if(menu!=null)check(p.containerMenu==menu&&menu.stillValid(p),"容器已改变或过远");
        if(delay>0){delay--;return false;}
        if(transfer!=null){if(transfer.advance())transfer=null;return false;}
        if(queue.isEmpty())return true;
        // A burst is confined to one already open container. Verify every predicted move.
        for(int i=0;i<4;i++){
            burst=false;
            if(queue.getFirst().advance()){queue.removeFirst();break;}
            if(!burst||transfer!=null||delay!=0)break;
        }
        return queue.isEmpty();
    }
    void once(Runnable action){queue.add(()->{action.run();return true;});}
    void interact(BlockPos pos,boolean craft,Job job){
        queue.add(new Job(){
            int age;
            public boolean advance(){
                if(age==0){
                    check(p.containerMenu==p.inventoryMenu,"出现额外容器界面");
                    check(inv(7).isEmpty()&&p.getOffhandItem().isEmpty(),"请保持第 8 格及副手为空");
                    if(!select(7))return false;
                    var hit=approach(pos,false);
                    if(hit==null)return false;
                    resetPath();
                    use(hit);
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
            closeMenu();menu=null;delay=4;
        });
    }

    List<Slot> storage(){
        return menu.slots.stream().filter(s->s.container!=p.getInventory()).toList();
    }
    Snapshot snapshot(BlockPos pos){
        var shells=new LinkedHashMap<String,Integer>();var items=new LinkedHashMap<String,Integer>();
        for(var s:storage()){
            ItemStack stack=s.getItem();
            if(!s.mayPickup(p))continue;
            if(Catalog.emptyBox(stack))Planner.add(shells,Catalog.id(stack),1);
            else if(pos!=null&&Catalog.box(stack))inspectBox(pos,s);
            else if(Catalog.plain(stack)&&Catalog.limit(Catalog.id(stack))>0)
                Planner.add(items,Catalog.id(stack),stack.getCount());
        }
        return new Snapshot(items,shells);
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
        input(menu,s.index,button,ContainerInput.PICKUP);
        delay=1;
    }
    // Only ordinary storage screens have predictable quick-move ordering.
    boolean shortcut(Slot from,Slot to,int n){
        if(!(menu instanceof ChestMenu||menu instanceof ShulkerBoxMenu)||from.getItem().getCount()!=n)return false;
        var piece=from.getItem().copy();
        int before=to.getItem().getCount();
        check(menu.getCarried().isEmpty()&&from.mayPickup(p)&&n>0&&to.mayPlace(piece)
            &&(before==0||ItemStack.isSameItemSameComponents(piece,to.getItem()))
            &&before+n<=to.getMaxStackSize(piece),"快捷搬运前槽位已变化");
        if(to.container==p.getInventory()){
            if(before!=0)return false;
            int slot=to.getContainerSlot();
            if(slot<=8)input(menu,from.index,slot,ContainerInput.SWAP);
            else{
                // Use the reserved empty hand as a temporary hotbar slot for a whole stack.
                check(inv(7).isEmpty(),"快捷栏第 8 格已变化");
                input(menu,from.index,7,ContainerInput.SWAP);
                check(ItemStack.matches(inv(7),piece)&&from.getItem().isEmpty()&&to.getItem().isEmpty(),"快捷取料已中断");
                input(menu,to.index,7,ContainerInput.SWAP);
                check(inv(7).isEmpty(),"快捷栏归位失败");
            }
        }else{
            // Vanilla merges compatible stacks before using an empty slot.
            var first=storage().stream().filter(s->s.mayPlace(piece)&&ItemStack.isSameItemSameComponents(piece,s.getItem())
                &&s.getItem().getCount()<s.getMaxStackSize(piece)).findFirst()
                .orElseGet(()->storage().stream().filter(s->s.mayPlace(piece)&&s.getItem().isEmpty()).findFirst().orElse(null));
            if(first!=to)return false;
            input(menu,from.index,0,ContainerInput.QUICK_MOVE);
        }
        check(from.getItem().isEmpty()&&menu.getCarried().isEmpty()&&ItemStack.isSameItemSameComponents(to.getItem(),piece)
            &&to.getItem().getCount()==before+n,"快捷搬运未生效，已停止");
        quickMoves++;burst=true;
        return true;
    }
    // Split with a half-stack pickup where possible. For a large portion, put back the smaller remainder.
    final class Transfer implements Job {
        final Slot from,to;
        final ItemStack piece;
        final int initial,amount;
        int put,left,held;
        boolean returned;
        Transfer(Slot from,Slot to,int n){
            check(menu.getCarried().isEmpty()&&from.mayPickup(p)&&from.getItem().getCount()>=n&&n>0,"源物品已改变");
            this.from=from;this.to=to;amount=n;piece=from.getItem().copy();initial=to.getItem().getCount();
            check(to.mayPlace(piece)&&(initial==0||ItemStack.isSameItemSameComponents(piece,to.getItem()))
                &&initial+n<=to.getMaxStackSize(piece),"目标格已改变");
            int half=(piece.getCount()+1)/2;
            boolean split=n<=half&&n<piece.getCount()&&from.mayPlace(piece);
            held=split?half:piece.getCount();
            left=piece.getCount()-held;
            click(from,split?1:0);
        }
        public boolean advance(){
            ItemStack cur=menu.getCarried();
            if(put>0)check(ItemStack.isSameItemSameComponents(to.getItem(),piece)&&to.getItem().getCount()==initial+put,"服务器未确认移入物品");
            if(returned||held==0){
                if(!(menu instanceof CraftingMenu&&from.index==0))check(from.getItem().getCount()==piece.getCount()-amount,"拆分后源格数量不匹配");
                check(cur.isEmpty(),"光标未清空，已暂停");return true;
            }
            for(int i=0;i<6;i++){
                cur=menu.getCarried();
                check(ItemStack.isSameItemSameComponents(cur,piece)&&cur.getCount()==held,"物品同步不一致");
                if(held==amount-put){
                    click(to,0);put=amount;held=0;break;
                }
                if(put==amount||held-(amount-put)<amount-put){
                    var old=from.getItem();
                    check(old.getCount()==left&&(left==0||ItemStack.isSameItemSameComponents(old,piece))&&from.mayPlace(cur),"不能退回拆分余量");
                    if(put==amount){click(from,0);returned=true;break;}
                    click(from,1);left++;held--;
                }else{click(to,1);put++;held--;}
            }
            return false;
        }
    }
    void move(Slot from,Slot to,int n){if(!shortcut(from,to,n))transfer=new Transfer(from,to,n);}
    void scan(){
        collected=false;
        seen.clear();packed.clear();locations.setLength(0);filledBoxes=0;
        var sources=order.sources(level,true);
        sources.removeIf(excluded::contains);
        check(!sources.isEmpty(),"仓区没有可识别的容器");
        sources.sort(Comparator.comparingDouble(pos->p.distanceToSqr(pos.getCenter())));
        orderSources(sources);
        for(var pos:sources){
            interact(pos,false,()->{seen.put(pos,snapshot(pos));if(seen.size()==1||seen.size()%10==0)message("盘点 "+seen.size()+" / "+sources.size());return true;});
        }
        once(this::planNext);
    }
    void planNext(){
        var stock=new LinkedHashMap<String,Integer>();
        var shells=new LinkedHashMap<String,Integer>();
        for(var s:seen.values()){
            s.shells.forEach((k,v)->Planner.add(shells,k,v));
            s.items.forEach((k,v)->Planner.add(stock,k,v));
        }
        int boxes=shells.values().stream().mapToInt(Integer::intValue).sum();
        var wanted=new LinkedHashMap<>(remaining);
        staged.forEach((k,n)->Planner.add(wanted,k,-n));
        if(!staged.isEmpty()){
            check(Catalog.emptyBox(inv(8))&&Catalog.id(inv(8)).equals(shellId),"预留空盒已变动");
            boxes++;
        }else shellId=shells.keySet().stream().filter(remaining::containsKey).findFirst()
            .orElse(shells.isEmpty()?null:shells.keySet().iterator().next());
        boolean credit=shellId!=null&&remaining.containsKey(shellId);
        var display=new LinkedHashMap<>(stock);display.putAll(shells);
        report(display,seen.size(),boxes);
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
        staged.forEach((k,n)->{
            check(pocket.getOrDefault(k,0)>=n,"暂存成品已变动");
            Planner.add(pocket,k,-n);Planner.add(stock,k,-n);
        });
        int cap=execute?Math.min(27-stagedSlots(),Math.max(1,free-3)):27;
        boolean limited=false;
        int perItem=64;
        do{
            Map<String,Integer> need=wanted;
            if(cap==1&&perItem<64){
                need=new LinkedHashMap<>();
                for(var e:wanted.entrySet())need.put(e.getKey(),Math.min(perItem,e.getValue()));
            }
            batch=planner.next(need,stock,cap,order.craft());
            take=new LinkedHashMap<>(batch.take);
            pocket.forEach((k,v)->Planner.add(take,k,-Math.min(v,take.getOrDefault(k,0))));
            if(!execute||batch.peakSlots(Catalog::limit)+1<=free)break;
            limited=true;
            if(cap==1&&perItem>1)perItem/=2;
            else cap=Math.min(cap-1,Math.max(1,batch.slots-1));
        }while(cap>0);
        var info=Bridge.summary(seen.size(),0,boxes,remaining,display,batch,planner,order.craft());
        if(filledBoxes>0){
            int split=info.indexOf('\n')+1;
            info=info.substring(0,split)+"盒内只读 · "+filledBoxes+" 盒 · "+packed.size()+" 种 · 不计入散货\n"
                +locations+(locations.length()>=12000?"更多盒内位置已省略\n":"")+info.substring(split);
        }
        if(!execute){completed=true;result=info;message(info);return;}
        if(cap<1||boxes<1||(batch.cargo.isEmpty()&&!credit)){
            if(!staged.isEmpty()){
                batch=new Planner.Batch(Map.of());
                deliver(false);
                return;
            }
            result="未全部完成 · "+(cap<1?"背包空间不足":boxes<1?"缺空潜影盒":"缺料")+" · 已交付 "+trips+" 盒\n"+info;message(result);return;
        }
        checkPad();tool();
        message("第 "+(trips+1)+" 盒 · 取料 "+batch.slots+" 格\n"+info);
        boolean found=!staged.isEmpty();
        for(var e:seen.entrySet()){
            boolean getBox=!found && e.getValue().shells.containsKey(shellId);
            if(getBox)found=true;
            if(getBox||!Collections.disjoint(e.getValue().items.keySet(),take.keySet()))
                interact(e.getKey(),false,()->grab(getBox));
        }
        once(()->{check(take.isEmpty()&&Catalog.emptyBox(inv(8)),"货架库存改变，请重新盘点");collected=true;});
        if(!batch.steps.isEmpty()){
            step=cycle=slot=wait=0;
            once(()->message("工作台合成 · "+batch.craftTotals()));
            interact(order.station(),true,this::craft);
        }
        if(!credit&&limited&&!batch.cargo.equals(wanted)&&stagedSlots()+batch.slots<27){
            once(()->{
                batch.cargo.forEach((id,n)->Planner.add(staged,id,n));
                refills++;
                message("同一盒继续备料 · 暂存 "+staged+" · 未交付");
                scan();
            });
        }else deliver(credit);
    }
    void deliver(boolean credit){
        staged.forEach((k,n)->Planner.add(batch.cargo,k,n));
        staged.clear();
        load=new LinkedHashMap<>(batch.cargo);
        if(batch.cargo.isEmpty()){
            once(()->{shell=((BlockItem)inv(8).getItem()).getBlock();boxCountBefore=0;});
        }else{
            once(()->{wait=0;turn=0;message("放置并装填潜影盒");});
            queue.add(this::place);
            interact(pad,false,this::fill);
            once(()->{wait=0;turn=0;boxCountBefore=matchingBoxes();message(inv(0).isEmpty()?"空手回收本批潜影盒":"用镐回收本批潜影盒");});
            queue.add(this::mine);
        }
        queue.add(this::pickup);
        once(()->message("已拾取 · 前往收货点"));
        if(order.target()!=null)interact(order.target(),false,this::unload);
        else queue.add(this::handoff);
        once(()->{
            batch.cargo.forEach((k,v)->Planner.add(remaining,k,-v));
            if(credit)Planner.add(remaining,shellId,-1);
            trips++;
            boxSlot=-1;shipment=null;
            if(remaining.isEmpty()){
                // Only return known plain recipe surplus through a normal source menu.
                if(!batch.surplus.isEmpty())for(var pos:seen.keySet()){
                    var be=level.getBlockEntity(pos);
                    if(be instanceof ChestBlockEntity||be instanceof BarrelBlockEntity){
                        interact(pos,false,this::returnSurplus);break;
                    }
                }
                once(()->{completed=true;result="任务完成 · 已交付 "+trips+" 盒，请核对余料";message(result);});
            }
            else scan();
        });
    }
    boolean returnSurplus(){
        for(var e:batch.surplus.entrySet()){
            var src=playerMatch(it->equal(it,e.getKey()));
            if(src==null)continue;
            var piece=src.getItem();
            for(var dst:storage()){
                var old=dst.getItem();
                if(!dst.mayPlace(piece)||!old.isEmpty()&&!ItemStack.isSameItemSameComponents(old,piece))continue;
                int amount=Math.min(e.getValue(),Math.min(piece.getCount(),dst.getMaxStackSize(piece)-old.getCount()));
                if(amount<1)continue;
                move(src,dst,amount);Planner.add(batch.surplus,e.getKey(),-amount);return false;
            }
        }
        return true;
    }
    boolean grab(boolean getBox){
        for(var s:storage()){
            var item=s.getItem();
            if(!s.mayPickup(p))continue;
            if(getBox&&inv(8).isEmpty()&&Catalog.emptyBox(item)&&Catalog.id(item).equals(shellId)){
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
    int portion=1;
    boolean fillRecipe(Planner.Step recipe){return false;}
    boolean quickResult(Planner.Step recipe){return false;}
    boolean verifying;
    boolean verifyResult(Planner.Step recipe){return false;}
    void nextRecipe(Planner.Step s){
        wait=slot=0;
        cycle+=portion;
        if(cycle==s.times()){cycle=0;step++;}
        portion=1;
    }
    boolean craft(){
        if(step>=batch.steps.size())return true;
        var s=batch.steps.get(step);
        if(verifying){
            if(verifyResult(s)){verifying=false;nextRecipe(s);}
            return false;
        }
        if(slot==0&&fillRecipe(s)){
            slot=9;delay=1;return false;
        }
        while(slot<9){
            String id=s.grid().get(slot);
            var cell=menu.getSlot(1+slot++);
            check(cell.getItem().isEmpty(),"合成格非空，已停止");
            if(id.isEmpty())continue;
            var src=playerMatch(i->equal(i,id));
            check(src!=null,"背包缺少 "+id);
            move(src,cell,1);return false;
        }
        check(menu.getCarried().isEmpty(),"合成光标尚未清空");
        for(int i=0;i<9;i++){
            var cell=menu.getSlot(i+1).getItem();var id=s.grid().get(i);
            check(id.isEmpty()?cell.isEmpty():equal(cell,id)&&cell.getCount()==portion,"合成格与配方不一致，请检查工作台");
        }
        Slot out=menu.getSlot(0);
        if(!equal(out.getItem(),s.rule().output())||out.getItem().getCount()!=s.rule().count()){
            check(++wait<=60,"服务器配方不匹配 "+s.rule().output());return false;
        }
        if(quickResult(s)){verifying=true;wait=0;return false;}
        check(portion==1,"批量合成接口已改变");
        move(out,spare(out.getItem(),s.rule().count()),s.rule().count());
        nextRecipe(s);
        return false;
    }
    // A shulker drops as a real entity. Another player can collect it during the pickup delay.
    static boolean pickupClear(Player self,BlockPos pos){
        for(var other:self.level().players()){
            if(other!=self&&other.isAlive()&&!other.isSpectator()&&other.distanceToSqr(pos.getCenter())<9.0)return false;
        }
        return true;
    }
    int blockedTicks,clearTicks;
    boolean safeToHandleBox(){
        if(pickupClear(p,pad)){
            if(blockedTicks==0)return true;
            if(++clearTicks<10)return false;
            blockedTicks=clearTicks=0;
            message("装盒位已清空，继续作业");return true;
        }
        if(digging){stopDig();digging=false;turn=0;wait=0;}
        if(blockedTicks==0||clearTicks>0)resetPath();
        clearTicks=0;
        if(blockedTicks++%100==0)message("等待其他玩家离开装盒位 3 格范围 · "+Order.coords(pad));
        check(blockedTicks<=2400,"装盒位旁仍有玩家，已停止，请核对背包及 "+Order.coords(pad));
        return false;
    }
    boolean place(){
        if(turn==0){
            if(!safeToHandleBox())return false;
            checkPad();if(!select(8))return false;
            check(Catalog.emptyBox(inv(8)),"未取得空盒");
            var hit=approach(pad.below(),true);
            if(hit==null)return false;
            resetPath();shell=((BlockItem)inv(8).getItem()).getBlock();
            use(hit);
            turn=1;delay=8;return false;
        }
        check(++wait<60,"无法放置空盒");
        return level.getBlockState(pad).getBlock()==shell&&inv(8).isEmpty();
    }
    boolean fill(){
        check(level.getBlockState(pad).getBlock()==shell,"装盒位方块已改变");
        if(load.equals(batch.cargo))check(storage().stream().allMatch(s->s.getItem().isEmpty()),"装盒位不是空盒");
        if(load.isEmpty()){
            check(snapshot(null).items.equals(batch.cargo),"装盒复核失败");return true;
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
            resetPath();stopDig();digging=false;wait=0;delay=6;return true;
        }
        check(level.getBlockState(pad).getBlock()==shell,"只允许回收本次放置的盒子");
        if(!safeToHandleBox())return false;
        check(++wait<300,"回收超时 "+Order.coords(pad));tool();if(!select(0))return false;
        var hit=approach(pad,false);
        if(hit==null)return false;
        digging=true;dig(hit,turn++==0);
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
        int count=0;for(int i=0;i<36;i++)if(matchesCargo(inv(i)))count++;return count;
    }
    boolean pickup(){
        check(++wait<180,"没有拾取到本批潜影盒，请先核对附近玩家背包和装盒位 "+Order.coords(pad));
        if(matchingBoxes()<=boxCountBefore){
            if(wait>10)walkToDrop();
            return false;
        }
        resetPath();
        for(int i=0;i<36;i++)if(matchesCargo(inv(i))){
            if(boxSlot<0||i==7||i==8)boxSlot=i;
        }
        check(boxSlot>=0,"找不到已装盒物品");
        if(boxSlot==0||boxSlot==7||boxSlot==8){
            int spare=-1;
            for(int i=9;i<36;i++)if(inv(i).isEmpty()){spare=i;break;}
            check(spare>=0,"潜影盒已到背包，请腾出第 8、9 格后继续");
            var invMenu=p.inventoryMenu;
            check(p.containerMenu==invMenu&&invMenu.getCarried().isEmpty(),"请关闭界面并清空光标");
            int idx=invMenu.findSlot(p.getInventory(),spare).orElseThrow();
            input(invMenu,idx,boxSlot,ContainerInput.SWAP);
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
            if(++wait%100==1)message("收货箱已满，等待空位 · F8 停止");
            return false;
        }
        move(playerSlot(boxSlot),dst.get(),1);shipment=null;return false;
    }
}
