package boxcrew;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

/** Lazy client-only bridge. Use only transient patterns and exact ingredient budgets. */
final class ScrollCraft {
    private ScrollCraft(){}
    static boolean available(){
        return FabricLoader.getInstance().getModContainer("itemscroller")
            .map(m->m.getMetadata().getVersion().getFriendlyString().startsWith("0.31.")).orElse(false);
    }
    static boolean fill(AbstractContainerScreen<?> screen,Planner.Step step,boolean batch){
        return Adapter.fill(screen,step,batch);
    }
    static void take(AbstractContainerScreen<?> screen){
        Adapter.take(screen);
    }
    static void click(AbstractContainerScreen<?> screen,int slot,int button,ContainerInput action){
        Adapter.click(screen,slot,button,action);
    }
    private static final class Adapter {
        static void take(AbstractContainerScreen<?> screen){
            fi.dy.masa.itemscroller.util.InventoryUtils.shiftClickSlot(screen,0);
        }
        static boolean fill(AbstractContainerScreen<?> screen,Planner.Step step,boolean batch){
            var grid=step.grid();
            var result=fi.dy.masa.itemscroller.recipes.CraftingHandler.getFirstCraftingOutputSlotForGui(screen);
            if(result!=screen.getMenu().getSlot(0))return false;
            // A transient pattern supplies the expected result without saving or clearing a player's recipe.
            var pattern=new fi.dy.masa.itemscroller.recipes.RecipePattern(){
                final ItemStack output=new ItemStack(Catalog.item(step.rule().output()),step.rule().count());
                @Override public ItemStack getResult(){return output;}
            };
            pattern.ensureRecipeSizeAndClearRecipe(9);
            var items=pattern.getRecipeItems();
            for(int i=0;i<9;i++){
                var id=grid.get(i);
                items[i]=id.isEmpty()?ItemStack.EMPTY:new ItemStack(Catalog.item(id));
            }
            if(batch){
                // Only from an empty grid with no surplus of any ingredient in the inventory.
                fi.dy.masa.itemscroller.util.InventoryUtils.craftEverythingPossibleWithCurrentRecipe(pattern,screen);
            }else fi.dy.masa.itemscroller.util.InventoryUtils.tryMoveItemsToFirstCraftingGrid(pattern,screen,false);
            return true;
        }
        static void click(AbstractContainerScreen<?> screen,int slot,int button,ContainerInput action){
            fi.dy.masa.itemscroller.util.InventoryUtils.clickSlot(screen,slot,button,action);
        }
    }
}
