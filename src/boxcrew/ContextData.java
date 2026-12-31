package boxcrew;

import java.nio.file.*;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.Level;

/** Only primitive values, IDs and quantities leave the game thread. Never export Settings or chat. */
final class ContextData {
    static Map<String,Integer> demand=Map.of(),stock=Map.of(),packed=Map.of();
    static int containers,empty;
    static String scanArea="";
    static long scanned;
    static Level scannedLevel;
    static void inventory(String area,Map<String,Integer> counts,int n,int boxes,Map<String,Integer> inside){
        packed=Map.copyOf(inside);
        stock=Map.copyOf(counts);containers=n;empty=boxes;
        scanned=System.currentTimeMillis();scanArea=area;scannedLevel=Client.mc().level;
    }
    static void reset(){
        demand=stock=packed=Map.of();scannedLevel=null;scanned=0;containers=empty=0;scanArea="";
    }
    static String capture(){
        var c=Client.cfg;
        var mc=Client.mc();
        var data=new LinkedHashMap<String,Object>();
        data.put("created",System.currentTimeMillis());
        data.put("materials",demand);data.put("materialKinds",demand.size());
        data.put("dimension",mc.level.dimension().identifier().toString());
        data.put("warehouseChunks",c.area);
        data.put("workbench",c.table);
        data.put("workbenchesNearby",Stations.find().stream().limit(16).map(Order::coords).toList());
        data.put("mode",c.bridge?"carpet":"client");
        data.put("craft",c.craft);
        if(scannedLevel==mc.level && scanArea.equals(c.area.trim()) && scanned>0){
            data.put("lastScanTime",scanned);
            data.put("packedPreviewOnly",packed);
            data.put("lastClientScan",Map.of("time",scanned,"containers",containers,"stock",stock,"emptyBoxes",empty));
        }
        return BoxCrew.JSON.toJson(data);
    }
    static Path file(){return FabricLoader.getInstance().getConfigDir().resolve("boxcrew-mcp-state.json");}
    static void export(){
        try{
            var out=file();
            var tmp=Files.createTempFile(out.getParent(),"boxcrew-snapshot-",".tmp");
            Files.writeString(tmp,capture());
            Files.move(tmp,out,StandardCopyOption.REPLACE_EXISTING);
            Client.message("已导出只读 MCP 快照 · 15 分钟内有效，可手动清除");
        }catch(Exception e){throw new IllegalStateException("MCP 快照保存失败");}
    }
    static void clearExport(){
        try{Files.deleteIfExists(file());Client.message("本机 MCP 快照已清除");}
        catch(Exception e){throw new IllegalStateException("快照无法清除");}
    }
}
