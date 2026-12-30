package boxcrew;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.block.ShulkerBoxBlock;

final class Catalog {
    static String id(Item i){return BuiltInRegistries.ITEM.getKey(i).toString();}
    static String id(ItemStack s){return id(s.getItem());}
    static Item item(String s){return BuiltInRegistries.ITEM.getOptional(Identifier.parse(s)).orElseThrow(()->new IllegalArgumentException("未知物品 "+s));}
    static int limit(String s){
        var i=item(s);
        return i.canFitInsideContainerItems() && i!=Items.AIR ? i.getDefaultMaxStackSize():0;
    }
    static boolean plain(ItemStack s){
        return !s.isEmpty() && s.getComponentsPatch().isEmpty();
    }
    static boolean box(ItemStack s){return !s.isEmpty()&&s.getItem() instanceof BlockItem b && b.getBlock() instanceof ShulkerBoxBlock;}
    static boolean emptyBox(ItemStack s){
        return box(s)&&s.getCount()==1 && !s.has(DataComponents.CONTAINER_LOOT)
            && !s.has(DataComponents.BLOCK_ENTITY_DATA)
            && s.getOrDefault(DataComponents.CONTAINER,ItemContainerContents.EMPTY).nonEmptyItemCopyStream().findAny().isEmpty()
            && !s.has(DataComponents.CUSTOM_NAME)&&!s.has(DataComponents.CUSTOM_DATA);
    }
    static ItemStack pack(ItemStack shell,Map<String,Integer> cargo){
        if(!emptyBox(shell))throw new IllegalArgumentException("请提供无自定义名称的空潜影盒");
        List<ItemStack> list=new ArrayList<>();
        cargo.forEach((id,n)->{
            int cap=limit(id);
            if(cap<=0)throw new IllegalArgumentException("无法装入潜影盒 "+id);
            for(int i=0;i<n;i+=cap)list.add(new ItemStack(item(id),Math.min(n-i,cap)));
        });
        if(list.isEmpty()||list.size()>27)throw new IllegalArgumentException("装盒数量异常");
        var result=shell.copy();
        result.set(DataComponents.CONTAINER,ItemContainerContents.fromItems(list));
        return result;
    }
    static boolean allowedIngredient(Item i){
        return i!=Items.AIR && i.canFitInsideContainerItems() && i.getCraftingRemainder()==null;
    }
    static List<String> choices(Ingredient i){
        return i.items().map(h->h.value()).filter(Catalog::allowedIngredient).map(Catalog::id).sorted().toList();
    }
    static ArrayList<List<String>> blank(){return new ArrayList<>(Collections.nCopies(9,List.of()));}

    // Exact vanilla simple recipe classes only. Special recipes can copy components or return containers.
    static Planner.Book server(ServerLevel level){
        return fromManager(level.recipeAccess(),level.enabledFeatures());
    }
    static Planner.Book fromManager(RecipeManager manager,net.minecraft.world.flag.FeatureFlagSet flags){
        var book=new Planner.Book();
        outer:for(var holder:manager.getRecipes()){
            if(!(holder.value() instanceof CraftingRecipe r))continue;
            var grid=blank();
            if(r.getClass()==ShapedRecipe.class){
                var shaped=(ShapedRecipe)r;
                if(shaped.getWidth()>3||shaped.getHeight()>3)continue;
                var parts=shaped.getIngredients();
                for(int i=0;i<parts.size();i++){
                    if(parts.get(i).isEmpty())continue;
                    var options=choices(parts.get(i).get());
                    if(options.isEmpty())continue outer;
                    grid.set(i/shaped.getWidth()*3+i%shaped.getWidth(),options);
                }
            }else if(r.getClass()==ShapelessRecipe.class){
                int k=0;
                for(var input:r.placementInfo().ingredients()){
                    var options=choices(input);
                    if(k>=9||options.isEmpty())continue outer;
                    grid.set(k++,options);
                }
            }else continue;
            var out=r.assemble(CraftingInput.EMPTY);
            if(plain(out)&&out.getItem().isEnabled(flags)&&limit(id(out))>0)
                book.putRule(new Planner.Rule(id(out),out.getCount(),grid));
        }
        book.sortRules(); return book;
    }

    static void verify(ServerLevel level,Planner.Step s){
        var input=CraftingInput.of(3,3,s.grid().stream().map(x->x.isEmpty()?ItemStack.EMPTY:new ItemStack(item(x))).toList());
        var recipe=level.recipeAccess().getRecipeFor(RecipeType.CRAFTING,input,level)
            .orElseThrow(()->new IllegalStateException("配方已变更 "+s.rule().output())).value();
        if(recipe.getClass()!=ShapedRecipe.class&&recipe.getClass()!=ShapelessRecipe.class)
            throw new IllegalStateException("工作台配方冲突");
        var result=recipe.assemble(input);
        if(!plain(result)||!id(result).equals(s.rule().output())||result.getCount()!=s.rule().count()
            ||recipe.getRemainingItems(input).stream().anyMatch(i->!i.isEmpty()))
            throw new IllegalStateException("工作台产物不一致 "+s.rule().output());
    }

    static List<String> ingredient(JsonElement el){
        var options=new TreeSet<String>();
        if(el.isJsonArray()){
            for(var child:el.getAsJsonArray())options.addAll(ingredient(child));
        }else {
            String value=el.getAsString();
            if(value.startsWith("#")){
                var tag=TagKey.create(Registries.ITEM,Identifier.parse(value.substring(1)));
                for(var h:BuiltInRegistries.ITEM.getTagOrEmpty(tag))if(allowedIngredient(h.value()))options.add(id(h.value()));
            }else if(allowedIngredient(item(value)))options.add(id(item(value)));
        }
        if(options.isEmpty())throw new IllegalArgumentException("无可用原料");
        return List.copyOf(options);
    }

    static Planner.Rule parse(JsonObject obj){
        var grid=blank();
        switch(obj.get("type").getAsString()){
            case "minecraft:crafting_shaped" -> {
                var key=obj.getAsJsonObject("key");
                int row=0;
                for(var e:obj.getAsJsonArray("pattern")){
                    String line=e.getAsString();
                    for(int j=0;j<line.length();j++)if(line.charAt(j)!=' ')
                        grid.set(row*3+j,ingredient(key.get(line.substring(j,j+1))));
                    row++;
                }
            }
            case "minecraft:crafting_shapeless" -> {
                int k=0;
                for(var e:obj.getAsJsonArray("ingredients"))grid.set(k++,ingredient(e));
            }
            default -> {return null;}
        }
        var out=obj.getAsJsonObject("result");
        if(out.has("components"))return null;
        var id=out.get("id").getAsString();
        if(limit(id)<=0)return null;
        return new Planner.Rule(id,out.has("count")?out.get("count").getAsInt():1,grid);
    }

    static Planner.Book local() throws IOException {
        var root=FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
            .findPath("data/minecraft/recipe").orElseThrow(()->new IOException("本机未找到原版工作台配方"));
        return read(root);
    }
    static Planner.Book read(Path root) throws IOException {
        var book=new Planner.Book();
        try(var paths=Files.walk(root)){
            for(var path:paths.filter(p->p.toString().endsWith(".json")).sorted().toList()){
                try{
                    var r=parse(JsonParser.parseString(Files.readString(path)).getAsJsonObject());
                    if(r!=null)book.putRule(r);
                }catch(RuntimeException unsupported){/* Unavailable tags, components or remainders. */}
            }
        }
        if(book.isEmpty())throw new IOException("工作台配方为空");
        book.sortRules(); return book;
    }
}
