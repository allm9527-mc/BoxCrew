package boxcrew;

import java.util.*;

/** Give each partial box of a material to a single worker. Distribute only full boxes in bulk. */
final class Split {
    static List<Map<String,Integer>> parts(Map<String,Integer> demand,int n){
        if(n<1||n>8)throw new IllegalArgumentException("执行者数量无效");
        return distribute(demand,n);
    }
    static List<Map<String,Integer>> assigned(Order order,Map<String,String> assign){
        if(assign.isEmpty())return parts(order.demand(),order.bots().size());
        int n=order.bots().size();
        var result=new ArrayList<Map<String,Integer>>();
        for(int i=0;i<n;i++)result.add(new LinkedHashMap<>());
        var free=new LinkedHashMap<>(order.demand());
        for(var e:assign.entrySet()){
            int index=order.bots().indexOf(e.getValue());
            Bridge.check(index>=0&&free.containsKey(e.getKey()),"无效分工");
            result.get(index).put(e.getKey(),free.remove(e.getKey()));
        }
        var shared=parts(free,n);
        for(int i=0;i<n;i++){
            var ordered=new LinkedHashMap<String,Integer>();
            var part=result.get(i);part.putAll(shared.get(i));
            for(var k:order.demand().keySet())if(part.containsKey(k))ordered.put(k,part.get(k));
            result.set(i,ordered);
        }
        return result;
    }
    static List<Map<String,Integer>> distribute(Map<String,Integer> demand,int n){
        if(n<1||n>32)throw new IllegalArgumentException("分片数量无效");
        var result=new ArrayList<Map<String,Integer>>();
        var load=new int[n];
        for(int i=0;i<n;i++)result.add(new LinkedHashMap<>());
        for(var e:demand.entrySet()){
            int stack=Catalog.limit(e.getKey());
            if(stack==0)continue;
            int capacity=27*stack;
            int boxes=e.getValue()/capacity, tail=e.getValue()%capacity;
            int each=boxes/n;
            if(each>0)for(int i=0;i<n;i++){
                result.get(i).put(e.getKey(),each*capacity);
                load[i]+=each*27;
            }
            for(int b=0;b<boxes%n;b++)assign(result,load,e.getKey(),capacity,27);
            if(tail>0)assign(result,load,e.getKey(),tail,(tail+stack-1)/stack);
        }
        int cursor=0;
        for(var e:demand.entrySet())if(Catalog.limit(e.getKey())==0){
            int count=e.getValue();
            int active=Math.max(1,(int)Arrays.stream(load).filter(x->x>0).count());
            for(int k=0;k<active;k++){
                int share=count/active+(k<count%active?1:0);
                if(share>0)result.get((cursor+k)%active).put(e.getKey(),share);
            }
            cursor=(cursor+count)%active;
        }
        return result;
    }
    private static void assign(List<Map<String,Integer>> result,int[] load,String id,int count,int slots){
        int i=0;
        for(int j=1;j<load.length;j++)if(load[j]<load[i])i=j;
        Planner.add(result.get(i),id,count);
        load[i]+=slots;
    }
}
