package boxcrew;

import java.util.*;

/** Keep material types together where possible. Split oversized lots across workers in stack units. */
final class Split {
    static List<Map<String,Integer>> parts(Map<String,Integer> demand,int n){
        if(n<1||n>8)throw new IllegalArgumentException("执行者数量无效");
        var result=new ArrayList<Map<String,Integer>>();
        var load=new int[n];
        for(int i=0;i<n;i++)result.add(new LinkedHashMap<>());
        for(var e:demand.entrySet()){
            int cap=Catalog.limit(e.getKey());
            if(cap==0)continue;
            int count=e.getValue();
            int slots=(count+cap-1)/cap;
            int base=slots/n,extra=slots%n;
            for(int i=0;i<n;i++){
                int v=Math.min(count,base*cap);
                if(v>0){result.get(i).put(e.getKey(),v);load[i]+=base;count-=v;}
            }
            for(int k=0;k<extra&&count>0;k++){
                int i=0;for(int j=1;j<n;j++)if(load[j]<load[i])i=j;
                int v=Math.min(count,cap);Planner.add(result.get(i),e.getKey(),v);load[i]++;count-=v;
            }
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
}
