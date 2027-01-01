package boxcrew;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.item.crafting.RecipeManager;
import static boxcrew.CraftStress.*;

/** Concurrent planner/recipe checks. No network calls and no game objects are mutated. */
final class BulkOrders {
    record Receipt(int units,int boxes,int cycles,long recipes,int peak,long millis){}
    static Receipt order(CraftStress test,Planner planner,String target){
        long started=System.nanoTime(),before=test.operations;
        boolean cart=target.equals(CART),disp=target.equals(DISP);
        int total=disp?500:300;
        var stock=new HashMap<String,Integer>();
        if(cart){stock.put(IRON,3000);stock.put(PLANKS,2400);}
        else{
            stock.put(STRING,total*3);stock.put(PLANKS,2*Math.ceilDiv(total*3,4));
            if(disp){stock.put(ROCK,3500);stock.put(DUST,500);}
        }
        int delivered=0,held=0,boxes=0,cycles=0,peak=0;
        while(delivered<total){
            int wanted=total-delivered-held;
            int reserved=Math.ceilDiv(held,Catalog.limit(target));
            int cap=27-reserved;
            require(wanted>0&&cap>0&&cycles++<32,"order stalled");
            Planner.Batch batch;
            while(true){
                batch=planner.next(Map.of(target,wanted),stock,cap,true);
                int high=reserved+batch.peakSlots(Catalog::limit);
                if(high<=32){peak=Math.max(peak,high);break;}
                cap=Math.min(cap-1,batch.slots-1);
                require(cap>0,"cannot fit a recipe");
            }
            require(batch.cargo.size()==1&&batch.cargo.containsKey(target),"missing product");
            test.verify(batch);
            batch.take.forEach((id,n)->Planner.add(stock,id,-n));
            batch.surplus.forEach((id,n)->Planner.add(stock,id,n));
            held+=batch.cargo.get(target);
            if(held+delivered==total||Math.ceilDiv(held,Catalog.limit(target))==27){
                int expected=Math.min(27*Catalog.limit(target),total-delivered);
                require(held==expected,"unnecessarily partial box");
                boxes++;delivered+=held;held=0;
            }
        }
        long recipes=test.operations-before;
        require(delivered==total&&stock.isEmpty()&&held==0,"unbalanced order");
        require(boxes==(disp?1:12),"unexpected box count");
        require(recipes==(disp?1375:cart?1200:525),"unexpected recipe count");
        return new Receipt(total,boxes,cycles,recipes,peak,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
    }
    static void run(RecipeManager rm,Planner.Book server,Planner.Book local,int count,int seconds)throws Exception{
        for(var book:List.of(server,local)){
            var test=new CraftStress(rm);
            for(var target:List.of(CART,DISP,BOW)){
                var r=order(test,new Planner(book,Catalog::limit),target);
                System.out.println("Order check "+target+" "+r);
            }
        }
        if(count==0)return;
        int lanes=Math.min(count,4);
        long started=System.nanoTime();
        var tests=new ArrayList<CraftStress>();
        for(int i=0;i<lanes;i++)tests.add(new CraftStress(rm));
        var worker=ThreadLocal.withInitial(new java.util.function.Supplier<CraftStress>(){
            final AtomicInteger index=new AtomicInteger();
            public CraftStress get(){return tests.get(index.getAndIncrement());}
        });
        long orders=0,items=0,operations=0,delivered=0;
        try(var pool=Executors.newFixedThreadPool(lanes,Thread.ofPlatform().priority(Thread.NORM_PRIORITY-1).factory())){
            do{
                var results=wave(worker,server,local,count,lanes,pool);
                orders+=count;items+=results.units;operations+=results.recipes;delivered+=results.boxes;
            }while(System.nanoTime()-started<seconds*1_000_000_000L);
        }
        System.out.printf("BulkTotal orders=%d products=%d simulatedRecipes=%d boxes=%d elapsedMs=%d%n",
            orders,items,operations,delivered,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
    }
    record Wave(long units,long recipes,long boxes){}
    static Wave wave(ThreadLocal<CraftStress> worker,Planner.Book server,Planner.Book local,
                     int count,int lanes,ExecutorService pool)throws Exception{
        var pending=new ArrayList<Future<Receipt>>(count);
        var start=new CountDownLatch(1);
        // Enqueue whole orders before allowing any of the workers to run.
        for(int i=0;i<count;i++){
            String target=(i&1)==0?CART:DISP;
            var book=(i&2)==0?local:server;
            pending.add(pool.submit(()->{
                start.await();
                return order(worker.get(),new Planner(book,Catalog::limit),target);
            }));
        }
        long began=System.nanoTime();
        start.countDown();
        long units=0,recipes=0,boxes=0,cycles=0;
        int peak=0;
        var times=new long[count];int index=0;
        for(var task:pending){
            var receipt=task.get(3,TimeUnit.MINUTES);
            units+=receipt.units;recipes+=receipt.recipes;boxes+=receipt.boxes;cycles+=receipt.cycles;
            peak=Math.max(peak,receipt.peak);times[index++]=receipt.millis;
        }
        long duration=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began);
        Arrays.sort(times);
        System.out.printf("BulkOrders orders=%d threads=%d units=%d simulatedRecipes=%d cycles=%d boxes=%d peak=%d elapsedMs=%d planningP95ms=%d%n",
            count,lanes,units,recipes,cycles,boxes,peak,duration,times[(count*95-1)/100]);
        return new Wave(units,recipes,boxes);
    }
}
