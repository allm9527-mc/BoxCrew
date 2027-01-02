package boxcrew;

import java.util.*;
import java.util.function.ToIntFunction;

/** Pure, bounded bill-of-materials planner shared by both executors. */
final class Planner {
    record Rule(String output, int count, List<List<String>> grid) {}
    record Step(Rule rule, List<String> grid, int times) {}
    static final class Book extends HashMap<String,List<Rule>> {
        void putRule(Rule r) {
            if(r.count>0 && r.count<=99 && r.grid.size()==9 &&
                r.grid.stream().anyMatch(x->!x.isEmpty()))
                computeIfAbsent(r.output,x->new ArrayList<>()).add(r);
        }
        void sortRules() {
            values().forEach(list->list.sort(Comparator.comparing(r->r.grid.toString())));
        }
    }

    static final class Batch {
        final Map<String,Integer> cargo = new LinkedHashMap<>(), take = new LinkedHashMap<>(),
            surplus = new LinkedHashMap<>(), raw = new HashMap<>(), missing = new LinkedHashMap<>();
        final List<Step> steps = new ArrayList<>();
        int slots;
        Batch(Map<String,Integer> stock) {raw.putAll(stock);}
        void restore(Batch src) {
            replace(take,src.take); replace(raw,src.raw); replace(surplus,src.surplus);
            steps.clear(); steps.addAll(src.steps);
        }
        Batch checkpoint(){var b=new Batch(Map.of()); b.restore(this);return b;}
        int available(String id) {return raw.getOrDefault(id,0)+surplus.getOrDefault(id,0);}
        void spend(String id,int n){
            int crafted=Math.min(n,surplus.getOrDefault(id,0));
            add(surplus,id,-crafted);
            add(raw,id,crafted-n); add(take,id,n-crafted);
        }
        // Simulate the ordered 3x3 operations, including non-stackable intermediate items.
        // Account for the *actual* occupied slots, not just the number of different items.
        int peakSlots(ToIntFunction<String> limit){
            var bag=new HashMap<>(take);
            int used=0;
            for(var entry:bag.entrySet())used+=stacks(entry.getValue(),limit.applyAsInt(entry.getKey()));
            int peak=used;
            for(var s:steps){
                var spend=new HashMap<String,Integer>();
                for(var id:s.grid)if(!id.isEmpty())add(spend,id,1);
                String output=s.rule.output;
                int max=limit.applyAsInt(output);
                for(int i=0;i<s.times;i++){
                    for(var e:spend.entrySet()){
                        int count=bag.getOrDefault(e.getKey(),0);
                        int size=limit.applyAsInt(e.getKey());
                        used+=stacks(count-e.getValue(),size)-stacks(count,size);
                        add(bag,e.getKey(),-e.getValue());
                    }
                    int before=bag.getOrDefault(output,0);
                    add(bag,output,s.rule.count);
                    used+=stacks(before+s.rule.count,max)-stacks(before,max);
                    peak=Math.max(peak,used);
                }
            }
            return peak;
        }
        static int stacks(int n,int max){
            if(n<0||max<=0)throw new IllegalStateException("无效的合成库存");
            return n==0?0:1+(n-1)/max;
        }
        Map<String,Integer> craftTotals(){
            Map<String,Integer> m=new LinkedHashMap<>();
            for(var s:steps) add(m,s.rule.output,s.times*s.rule.count);
            return m;
        }
        static void replace(Map<String,Integer> a,Map<String,Integer> b){a.clear();a.putAll(b);}
    }

    // "need" is one grid minus the inventory. Each ingredient must occupy one divisible stack.
    static boolean exactBatch(Step s,int times,Map<String,Integer> need,Map<String,Integer> stacks,int room){
        if(times<2||times>s.times||s.grid.contains(s.rule.output)||times*s.rule.count>room||
            times*s.rule.count>Catalog.limit(s.rule.output))return false;
        var units=new HashMap<String,Integer>();
        for(String id:s.grid)if(!id.isEmpty())add(units,id,1);
        if(units.isEmpty()||!units.keySet().equals(need.keySet()))return false;
        for(var e:units.entrySet()){
            String id=e.getKey();
            if(stacks.getOrDefault(id,0)!=1||e.getValue()*times>Catalog.limit(id)||
                need.get(id)!=e.getValue()*(1-times))return false;
        }
        return true;
    }
    static void add(Map<String,Integer> m,String id,int n){
        if(n==0)return;
        int v=Math.addExact(m.getOrDefault(id,0),n);
        if(v<0)throw new IllegalStateException("库存不足 "+id);
        if(v==0)m.remove(id); else m.put(id,v);
    }
    private final Book book;
    private final ToIntFunction<String> limit;
    private final Set<String> path=new HashSet<>();
    private int budget;

    Planner(Book book,ToIntFunction<String> limit){this.book=book;this.limit=limit;}

    Batch next(Map<String,Integer> demand,Map<String,Integer> stock,int slots,boolean craft) {
        var b=new Batch(stock);
        // Reserve finished items before allowing recipes to consume them.
        for(var e:demand.entrySet()){
            String id=e.getKey();
            int n=Math.min(e.getValue(),b.raw.getOrDefault(id,0));
            add(b.raw,id,-n);
        }
        for(var e:demand.entrySet()){
            if(b.slots>=slots)break;
            String id=e.getKey();
            int max=limit.applyAsInt(id);
            if(max<=0) {b.missing.put(id,e.getValue());continue;}
            // Reserve the first type's capacity. Never cut a second type just to fill a gap.
            // A later, smaller lot can still fit, retaining the requested order among eligible types.
            int availableSlots=slots-b.slots;
            int target=craft?e.getValue():Math.min(e.getValue(),stock.getOrDefault(id,0));
            if(b.slots>0 && target>max*availableSlots)continue;
            int wanted=Math.min(e.getValue(),max*availableSlots);
            int direct=Math.min(wanted,stock.getOrDefault(id,0));
            add(b.take,id,direct);
            int done=direct;
            budget=2000;
            // Interleave e.g. bow -> dispenser instead of storing an entire stack of bows.
            var rules=book.get(id);
            boolean single=craft&&rules!=null&&rules.stream().anyMatch(rule->
                rule.grid.stream().flatMap(List::stream).anyMatch(k->limit.applyAsInt(k)==1));
            while(craft && done<wanted && budget>0){
                int n=single?1:wanted-done;
                while(n>0 && !obtain(b,id,n))n/=2;
                if(n==0)break;
                done+=n;
            }
            if(done>0){
                b.slots+=(done+max-1)/max;
                b.cargo.put(id,done);
            }
            if(done<wanted)b.missing.put(id,wanted-done);
        }
        return b;
    }

    private boolean obtain(Batch b,String id,int n){
        if(path.contains(id))return false;
        if(b.available(id)>=n){b.spend(id,n);return true;}
        var rules=book.get(id);
        if(rules==null||path.size()>=12||budget<=0||!path.add(id))return false;
        try{
            var point=b.checkpoint();
            int need=n-b.available(id);
            for(var r:rules){
                if(--budget<0)break;
                int times=(need+r.count-1)/r.count;
                if(times>8192)continue;
                List<String> used=new ArrayList<>();
                boolean ok=true;
                for(var slot:r.grid){
                    if(slot.isEmpty()){used.add("");continue;}
                    String found=null;
                    var choices=new ArrayList<>(slot);
                    choices.sort(Comparator.comparingInt(b::available).reversed());
                    for(var v:choices){
                        if(obtain(b,v,times)){found=v;break;}
                    }
                    if(found==null){ok=false;break;}
                    used.add(found);
                }
                if(ok){
                    if(!b.steps.isEmpty()&&b.steps.getLast().rule==r&&b.steps.getLast().grid.equals(used)){
                        var previous=b.steps.removeLast();
                        b.steps.add(new Step(r,previous.grid,previous.times+times));
                    }else b.steps.add(new Step(r,List.copyOf(used),times));
                    add(b.surplus,id,times*r.count);
                    b.spend(id,n);
                    return true;
                }
                b.restore(point);
            }
            return false;
        }finally{path.remove(id);}
    }

    // Show paths to missing ingredients without treating alternatives as mandatory.
    String explain(String id,Map<String,Integer> stock){
        var rules=book.get(id);
        if(rules==null)return "无可用工作台配方";
        var r=rules.getFirst();
        var costs=new LinkedHashMap<String,Integer>();
        for(var slot:r.grid)if(!slot.isEmpty()){
            String choice=slot.stream().max(Comparator.comparingInt(s->stock.getOrDefault(s,0))).orElseThrow();
            add(costs,choice+(slot.size()>1?" 等":""),1);
        }
        return "每 "+r.count+" 件可用 "+costs.toString().replace("minecraft:","");
    }
}
