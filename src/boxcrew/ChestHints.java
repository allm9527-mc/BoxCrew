package boxcrew;

import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import red.jackf.chesttracker.api.memory.MemoryBankAccess;

/** ChestTracker only influences visit order. Never count cached stacks as available. */
final class ChestHints {
    static int order(Level level,List<BlockPos> positions,Set<String> wanted) {
        if(!Client.cfg.track||!FabricLoader.getInstance().isModLoaded("chesttracker"))return 0;
        try {
            var bank=MemoryBankAccess.INSTANCE.getLoaded().orElse(null);
            if(bank==null)return 0;
            Set<BlockPos> likely=new HashSet<>();
            for(var p:positions){
                var memory=bank.getMemory(level,p).or(()->bank.getMemory(level,Order.partner(level,p)));
                if(memory.isPresent()&&memory.get().items().stream().anyMatch(stack->
                    Catalog.emptyBox(stack)||(!stack.isEmpty()&&wanted.contains(Catalog.id(stack)))))likely.add(p);
            }
            positions.sort(Comparator.comparingInt(p->likely.contains(p)?0:1));
            return likely.size();
        } catch(LinkageError|RuntimeException unavailable){return 0;}
    }
}
