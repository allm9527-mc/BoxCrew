package boxcrew;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.*;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.*;

/** One server-thread snapshot. Writes are staged and all affected slots are checked before applying. */
final class Warehouse {
    record Cell(Container inv,int index){
        ItemStack get(){return inv.getItem(index);}
        void set(ItemStack s){inv.setItem(index,s);}
    }
    final List<Cell> cells=new ArrayList<>(),boxes=new ArrayList<>(),returns=new ArrayList<>();
    final Map<String,Integer> stock=new LinkedHashMap<>();
    final Map<Cell,ItemStack> before=new LinkedHashMap<>(),after=new LinkedHashMap<>();
    int containers,skipped;

    static boolean usable(ServerPlayer p,BaseContainerBlockEntity c){
        return !(c instanceof RandomizableContainerBlockEntity r && r.getLootTable()!=null)
            && !c.isRemoved() && p.mayInteract(p.level(),c.getBlockPos()) && c.canOpen(p);
    }
    static Warehouse scan(Order order,ServerPlayer owner){
        Warehouse w=new Warehouse();
        for(BlockPos pos:order.sources(owner.level(),false)){
            if(owner.level().getBlockEntity(pos) instanceof BaseContainerBlockEntity c && usable(owner,c))
                w.index(c,Order.ordinary(c));
            else w.skipped++;
        }
        return w;
    }
    void index(Container inv, boolean storage){
        containers++;
        for(int i=0;i<inv.getContainerSize();i++){
            Cell cell=new Cell(inv,i);
            var s=cell.get();
            if(storage)returns.add(cell);
            if(Catalog.emptyBox(s))boxes.add(cell);
            else if(Catalog.plain(s)&&Catalog.limit(Catalog.id(s))>0){
                Planner.add(stock,Catalog.id(s),s.getCount()); cells.add(cell);
            }
        }
    }
    ItemStack read(Cell c){return after.containsKey(c)?after.get(c):c.get();}
    void write(Cell c,ItemStack s){
        before.computeIfAbsent(c,k->k.get().copy());after.put(c,s.copy());
    }
    void commit(){
        for(var e:before.entrySet())if(!ItemStack.matches(e.getKey().get(),e.getValue()))
            throw new IllegalStateException("库存发生变化，重新盘点");
        try{
            after.forEach(Cell::set);
            after.keySet().forEach(c->c.inv.setChanged());
        }catch(RuntimeException ex){
            before.forEach(Cell::set);throw ex;
        }
    }
    // A plain shell matching the order becomes a usable material after unloading.
    // A different colour or modified stack can transport cargo, but earns no credit.
    String preferShell(Map<String,Integer> demand){
        for(int i=0;i<boxes.size();i++){
            var s=boxes.get(i).get();
            if(!Catalog.emptyBox(s)||!Catalog.plain(s))continue;
            String id=Catalog.id(s);
            if(demand.getOrDefault(id,0)>0){
                Collections.swap(boxes,0,i);
                return id;
            }
        }
        return null;
    }
    Map<String,Integer> displayStock(){
        var result=new LinkedHashMap<>(stock);
        for(var slot:boxes){
            var s=slot.get();
            if(Catalog.plain(s)&&Catalog.emptyBox(s))Planner.add(result,Catalog.id(s),1);
        }
        return result;
    }
    ItemStack stageEmpty(Cell carrier,String id){
        if(id==null||boxes.isEmpty()||!carrier.get().isEmpty())throw new IllegalArgumentException("无法移交空盒");
        var cell=boxes.getFirst();
        var s=read(cell);
        if(!Catalog.emptyBox(s)||!Catalog.plain(s)||!Catalog.id(s).equals(id))
            throw new IllegalStateException("空盒发生变化，重新盘点");
        var copy=s.copy();
        write(cell,ItemStack.EMPTY);
        write(carrier,copy);
        return copy.copy();
    }
    ItemStack stage(Planner.Batch b,Cell carrier){
        if(!carrier.get().isEmpty())throw new IllegalStateException("假人背包位置被占");
        if(boxes.isEmpty())throw new IllegalStateException("仓库需要更多空潜影盒");
        Cell box=boxes.getFirst();
        ItemStack packed=Catalog.pack(box.get(),b.cargo);
        write(box,ItemStack.EMPTY);
        var pay=new HashMap<>(b.take);
        for(var cell:cells){
            var s=read(cell);
            String id=Catalog.id(s);
            int n=Math.min(s.getCount(),pay.getOrDefault(id,0));
            if(n==0)continue;
            if(!cell.inv.canTakeItem(carrier.inv(),cell.index,s))continue;
            write(cell,s.copyWithCount(s.getCount()-n));
            Planner.add(pay,id,-n);
            if(pay.isEmpty())break;
        }
        if(!pay.isEmpty())throw new IllegalStateException("不可取出 "+pay);
        for(var e:b.surplus.entrySet()){
            int n=e.getValue();
            var piece=new ItemStack(Catalog.item(e.getKey()));
            for(int pass=0;pass<2 && n>0;pass++) for(var slot:returns){
                var old=read(slot);
                if(pass==0 ? !ItemStack.isSameItemSameComponents(old,piece) : !old.isEmpty())continue;
                if(!slot.inv.canPlaceItem(slot.index,piece))continue;
                int moved=Math.min(n,Math.min(piece.getMaxStackSize(),slot.inv.getMaxStackSize(piece))-old.getCount());
                if(moved<=0)continue;
                write(slot,piece.copyWithCount(old.getCount()+moved));
                n-=moved;if(n==0)break;
            }
            if(n!=0)throw new IllegalStateException("仓库没有空位退回合成余料");
        }
        write(carrier,packed);
        return packed.copy();
    }

    static Cell free(Container inv,int slots,ItemStack item){
        for(int i=0;i<Math.min(slots,inv.getContainerSize());i++)
            if(inv.getItem(i).isEmpty()&&inv.canPlaceItem(i,item))return new Cell(inv,i);
        return null;
    }
    static boolean deliver(Cell carrier,ItemStack expected,Container target,int slots){
        if(!ItemStack.matches(carrier.get(),expected))throw new IllegalStateException("假人物品发生变化，已停止");
        var destination=free(target,slots,expected);
        if(destination==null)return false;
        var tx=new Warehouse();
        tx.write(carrier,ItemStack.EMPTY);tx.write(destination,expected);tx.commit();
        return true;
    }
}
