package boxcrew;

import java.nio.file.*;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;

final class Settings {
    String file="",area="",table="",dest="",pad="",bots="";
    static final String DEFAULT_PROMPT="备齐整个投影，优先处理红石元件，缺少的材料尽量合成。";
    String prompt=DEFAULT_PROMPT;
    boolean bridge=false,craft=true,machines=false;
    String part="1/1";
    boolean track=true,highlight=true,preview=true,scroller=true;
    static Path path(){return FabricLoader.getInstance().getConfigDir().resolve("boxcrew.json");}
    static Path root(){return FabricLoader.getInstance().getGameDir().resolve("schematics").toAbsolutePath().normalize();}
    static Settings load(){
        try{
            var s=BoxCrew.JSON.fromJson(Files.readString(path()),Settings.class);
            if(s!=null)return s;
        }catch(Exception ignored){}
        return new Settings();
    }
    void save(){
        try{Files.writeString(path(),BoxCrew.JSON.toJson(this));}
        catch(Exception ex){throw new IllegalStateException("配置文件无法写入");}
    }
    List<String> workers(){
        if(!bridge)return List.of();
        return Arrays.stream(bots.trim().split("[,，\\s]+")).filter(n->!n.isBlank()).toList();
    }
    Order order(Map<String,Integer> demand,List<String> names,boolean useCraft){
        if(!bridge){
            demand=share(demand,part);
            if(demand.isEmpty())throw new IllegalArgumentException("同类集中装盒，此分片无需配送");
        }
        return new Order(area.trim(),table.trim(),dest.trim(),names,craft&&useCraft,machines,demand);
    }
    // Each independently logged-in client owns a disjoint share of every requested quantity.
    static Map<String,Integer> share(Map<String,Integer> demand,String part){
        var split=part.trim().split("/",-1);
        if(split.length!=2)throw new IllegalArgumentException("账号分片请填 序号/总数，例如 1/2");
        int me=Integer.parseInt(split[0]),total=Integer.parseInt(split[1]);
        if(me<1||total<me||total>32)throw new IllegalArgumentException("分片编号应在 1 到总数之间，最多 32 份");
        if(total==1)return demand;
        return Split.distribute(new TreeMap<>(demand),total).get(me-1);
    }
    String signature(){return BoxCrew.JSON.toJson(this);}
}
