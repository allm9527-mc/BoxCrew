package boxcrew;

import java.util.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;

/** No game mutation. Check concrete vanilla grids, every intermediate and the raw-material balance. */
final class CraftStress {
    static final String CART="minecraft:hopper_minecart", BOW="minecraft:bow", DISP="minecraft:dispenser";
    static final String PLANKS="minecraft:oak_planks", IRON="minecraft:iron_ingot", ROCK="minecraft:cobblestone";
    static final String DUST="minecraft:redstone", STRING="minecraft:string", STICK="minecraft:stick";
    final Map<List<String>,ItemStack> results=new HashMap<>();
    final Map<String,List<CraftingRecipe>> byOutput=new HashMap<>();
    long batches,operations,items,orders;
    int peak;

    CraftStress(RecipeManager recipes){
        for(var holder:recipes.getRecipes()){
            if(!(holder.value() instanceof CraftingRecipe r)||!(r instanceof ShapedRecipe||r instanceof ShapelessRecipe))continue;
            var id=Catalog.id(r.assemble(CraftingInput.EMPTY));
            byOutput.computeIfAbsent(id,k->new ArrayList<>()).add(r);
        }
    }
    static void require(boolean b,String reason){if(!b)throw new AssertionError(reason);}
    static int slots(Map<String,Integer> bag){
        int n=0;
        for(var e:bag.entrySet()){
            int max=Catalog.limit(e.getKey());
            require(max>0&&e.getValue()>0,"invalid stack");
            n+=Math.ceilDiv(e.getValue(),max);
        }
        return n;
    }
    void verify(Planner.Batch b){
        var bag=new HashMap<>(b.take);
        int high=slots(bag);
        require(b.slots==slots(b.cargo)&&b.slots<=27,"wrong shell occupancy");
        for(var step:b.steps){
            var product=results.computeIfAbsent(step.grid(),ids->{
                var grid=CraftingInput.of(3,3,ids.stream().map(k->k.isEmpty()?ItemStack.EMPTY:new ItemStack(Catalog.item(k))).toList());
                return byOutput.get(step.rule().output()).stream().filter(r->r.matches(grid,null)).findFirst().orElseThrow().assemble(grid);
            });
            require(Catalog.id(product).equals(step.rule().output())&&product.getCount()==step.rule().count(),"wrong recipe");
            for(int i=0;i<step.times();i++){
                for(String id:step.grid())if(!id.isEmpty())Planner.add(bag,id,-1);
                Planner.add(bag,Catalog.id(product),product.getCount());
                high=Math.max(high,slots(bag));operations++;
            }
        }
        require(high==b.peakSlots(Catalog::limit),"incorrect peak");
        require(high<=32,"inventory overflow "+high);
        peak=Math.max(peak,high);
        b.cargo.forEach((id,n)->Planner.add(bag,id,-n));
        require(bag.equals(b.surplus),"non-conserving transfer");
        batches++;
    }
    void order(Planner planner,int carts,int bows,int dispensers){
        var left=new LinkedHashMap<String,Integer>();
        Planner.add(left,CART,carts);Planner.add(left,BOW,bows);Planner.add(left,DISP,dispensers);
        int sticks=3*(bows+dispensers);
        var inventory=new HashMap<String,Integer>();
        Planner.add(inventory,PLANKS,8*carts+2*Math.ceilDiv(sticks,4));Planner.add(inventory,IRON,10*carts);
        Planner.add(inventory,ROCK,7*dispensers);Planner.add(inventory,DUST,dispensers);Planner.add(inventory,STRING,sticks);
        for(int t=0;!left.isEmpty();t++){
            require(t<20,"no progress");
            var batch=planner.next(left,inventory,27,true);
            for(int cap=26;batch.peakSlots(Catalog::limit)>32&&cap>0;cap--)batch=planner.next(left,inventory,cap,true);
            if(batch.cargo.isEmpty())throw new AssertionError("stalled "+left+" "+inventory);
            verify(batch);
            batch.take.forEach((id,n)->Planner.add(inventory,id,-n));
            batch.surplus.forEach((id,n)->Planner.add(inventory,id,n));
            batch.cargo.forEach((id,n)->Planner.add(left,id,-n));
        }
        var expected=new HashMap<String,Integer>();
        Planner.add(expected,STICK,Math.ceilDiv(sticks,4)*4-sticks);
        require(inventory.equals(expected),"material balance");
        orders++;items+=carts+bows+dispensers;
    }
    static void run(RecipeManager rm,Planner.Book server,Planner.Book local,int seconds){
        var bench=new CraftStress(rm);
        var planners=List.of(new Planner(server,Catalog::limit),new Planner(local,Catalog::limit));
        require(Catalog.limit(CART)==1&&Catalog.limit(BOW)==1&&Catalog.limit(DISP)==64,"vanilla stack sizes");
        for(var p:planners){
            bench.order(p,27,0,0);bench.order(p,0,28,0);bench.order(p,0,0,64);
            bench.order(p,2,3,36);bench.order(p,32,41,85);
            var noString=p.next(Map.of(DISP,1),Map.of(ROCK,7,DUST,1,PLANKS,2),27,true);
            require(noString.cargo.isEmpty()&&noString.take.isEmpty()&&noString.steps.isEmpty(),"failed plan leaked work");
        }
        var random=new Random(82612);
        long start=System.nanoTime(),next=15;
        while(System.nanoTime()-start<seconds*1_000_000_000L){
            bench.order(planners.get((int)(bench.orders%2)),random.nextInt(32),random.nextInt(32),1+random.nextInt(80));
            long elapsed=(System.nanoTime()-start)/1_000_000_000L;
            if(elapsed>=next){bench.output(elapsed);next+=15;}
        }
        bench.output((System.nanoTime()-start)/1_000_000_000L);
    }
    void output(long elapsed){
        System.out.printf("CraftStress seconds=%d orders=%d batches=%d simulatedRecipes=%d products=%d peak=%d grids=%d%n",
            elapsed,orders,batches,operations,items,peak,results.size());
    }
}
