package boxcrew;

import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

/** Lazy client-only bridge. Never touch saved recipes, the recipe book, mass craft or drop hotkeys. */
final class ScrollCraft {
    private ScrollCraft(){}
    static boolean available(){
        return FabricLoader.getInstance().getModContainer("itemscroller")
            .map(m->m.getMetadata().getVersion().getFriendlyString().startsWith("0.31.")).orElse(false);
    }
    static boolean fill(AbstractContainerScreen<?> screen,List<String> grid){
        return Adapter.fill(screen,grid);
    }
    static void click(AbstractContainerScreen<?> screen,int slot,int button,ContainerInput action){
        Adapter.click(screen,slot,button,action);
    }
    private static final class Adapter {
        static boolean fill(AbstractContainerScreen<?> screen,List<String> grid){
            var result=fi.dy.masa.itemscroller.recipes.CraftingHandler.getFirstCraftingOutputSlotForGui(screen);
            if(result!=screen.getMenu().getSlot(0))return false;
            var pattern=new fi.dy.masa.itemscroller.recipes.RecipePattern();
            pattern.ensureRecipeSizeAndClearRecipe(9);
            var items=pattern.getRecipeItems();
            for(int i=0;i<9;i++){
                var id=grid.get(i);
                items[i]=id.isEmpty()?ItemStack.EMPTY:new ItemStack(Catalog.item(id));
            }
            // The false argument places exactly one recipe. Never retry after any input.
            fi.dy.masa.itemscroller.util.InventoryUtils.tryMoveItemsToFirstCraftingGrid(pattern,screen,false);
            return true;
        }
        static void click(AbstractContainerScreen<?> screen,int slot,int button,ContainerInput action){
            fi.dy.masa.itemscroller.util.InventoryUtils.clickSlot(screen,slot,button,action);
        }
    }
}
