package boxcrew;

import java.lang.reflect.Method;
import java.util.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/** Optional client integrations. Never load third-party classes on a dedicated server. */
public final class BoxView {
    private static Method lookup(String mod,String type,String method,Class<?>... params){
        if(FabricLoader.getInstance().isModLoaded(mod))try{
            return Class.forName(type).getMethod(method,params);
        }catch(ReflectiveOperationException|LinkageError ignored){}
        return null;
    }
    private static Method reader=lookup("better-shulker-hud","bettershulkerhud.util.ShulkerContentsHelper","getStacks",ItemStack.class);
    private static final Method active=lookup("better-shulker-hud","bettershulkerhud.compat.QuickShulkerExtractionController","hasActiveOperation");
    private static final Method open=lookup("quickshulker","net.kyrptonaught.quickshulker.client.ClientUtil","CheckAndSend",ItemStack.class,int.class);
    private static final CustomPacketPayload.Type<?> channel=channel();
    private static CustomPacketPayload.Type<?> channel(){
        if(open!=null)try{
            Object value=Class.forName("net.kyrptonaught.quickshulker.network.OpenShulkerPacket").getField("OPEN_SHULKER_PACKET_ID").get(null);
            if(value instanceof CustomPacketPayload.Type<?> type)return type;
        }catch(ReflectiveOperationException|LinkageError ignored){}
        return null;
    }
    static boolean quick(){
        return channel!=null && Client.mc().getConnection()!=null && ClientPlayNetworking.canSend(channel);
    }
    static boolean busy(){
        if(active!=null)try{return Boolean.TRUE.equals(active.invoke(null));}
        catch(ReflectiveOperationException|LinkageError ignored){}
        return false;
    }
    static String source(){return reader==null?Lang.ui("box_source"):"Better Shulker HUD";}
    static List<ItemStack> contents(ItemStack box){
        if(reader!=null)try{
            if(reader.invoke(null,box) instanceof List<?> list && list.size()==27 && list.stream().allMatch(ItemStack.class::isInstance))
                return list.stream().map(ItemStack.class::cast).toList();
        }catch(ReflectiveOperationException|LinkageError ignored){reader=null;}
        return Catalog.boxContents(box);
    }
    private static boolean own(Slot s){
        var mc=Client.mc();
        var p=mc.player;
        return p!=null && mc.screen instanceof InventoryScreen && p.containerMenu==p.inventoryMenu
            && !p.isCreative() && !p.isSpectator() && s.container==p.getInventory()
            && s.getContainerSlot()>=0 && s.getContainerSlot()<36
            && s.index>=0 && s.index<p.inventoryMenu.slots.size() && p.inventoryMenu.getSlot(s.index)==s
            && p.inventoryMenu.getCarried().isEmpty() && s.mayPickup(p)
            && Client.run==null && !Client.busy && !Volunteer.enabled && !busy();
    }
    public static boolean key(Slot s,KeyEvent event){
        if(s==null||event.key()!=GLFW.GLFW_KEY_V||event.modifiers()!=GLFW.GLFW_MOD_ALT||
            Client.cfg==null||!Client.cfg.preview||!Catalog.box(s.getItem())||!own(s)||!quick())return false;
        try{return Boolean.TRUE.equals(open.invoke(null,s.getItem(),s.index));}
        catch(ReflectiveOperationException|LinkageError ex){Client.message("QuickShulker 打开失败，请检查服务端版本");return true;}
    }
    public static boolean draw(GuiGraphicsExtractor g,Slot s,int mx,int my){
        var mc=Client.mc();
        if(s==null||mc.player==null||Client.cfg==null||!Client.cfg.preview||!Catalog.box(s.getItem())
            || !mc.player.containerMenu.getCarried().isEmpty() || busy())return false;
        var window=mc.getWindow();
        if(InputConstants.isKeyDown(window,GLFW.GLFW_KEY_LEFT_SHIFT)||InputConstants.isKeyDown(window,GLFW.GLFW_KEY_RIGHT_SHIFT))return false;
        boolean player=s.container==mc.player.getInventory();
        if(player&&!own(s))return false;
        var box=s.getItem();
        if(box.has(DataComponents.CONTAINER_LOOT)||box.has(DataComponents.BLOCK_ENTITY_DATA)&&!box.has(DataComponents.CONTAINER))return false;
        var slots=contents(box);
        int used=0,total=0;
        for(var item:slots)if(!item.isEmpty()){used++;total+=item.getCount();}
        int width=176,height=88;
        int x=Math.clamp(mx+14+width<g.guiWidth()?mx+14:mx-width-12,2,Math.max(2,g.guiWidth()-width-2));
        int y=Math.clamp(my-14,2,Math.max(2,g.guiHeight()-height-2));
        if(mx>=x&&mx<x+width)y=my>height+6?my-height-5:Math.min(g.guiHeight()-height-2,my+14);
        var f=mc.font;
        g.nextStratum();
        g.fill(x,y,x+width,y+height,0xff514078);
        g.fill(x+1,y+1,x+width-1,y+height-1,0xff171326);
        String label=Lang.ui("box_count",used,total);
        g.text(f,f.plainSubstrByWidth(box.getHoverName().getString(),width-f.width(label)-18),x+6,y+5,0xffe9dcff,false);
        g.text(f,label,x+width-6-f.width(label),y+5,0xffb2edd1,false);
        for(int i=0;i<27;i++){
            int left=x+8+18*(i%9),top=y+18+18*(i/9);
            g.fill(left-1,top-1,left+16,top+16,0xff342b47);
            if(slots.get(i).isEmpty())continue;
            g.item(slots.get(i),left,top);
        }
        g.nextStratum();
        for(int i=0;i<27;i++){
            var item=slots.get(i);
            if(item.isEmpty())continue;
            int left=x+8+18*(i%9),top=y+18+18*(i/9);
            if(item.getCount()>1){
                int size=f.width(String.valueOf(item.getCount()));
                g.fill(left+16-size,top+8,left+18,top+17,0xc0161124);
            }
            g.itemDecorations(f,item,left,top);
        }
        String hint=player&&quick()?Lang.ui("box_open"):Lang.ui("box_info",source());
        g.text(f,hint,x+7,y+74,0xffcabbe9,false);
        return true;
    }
}
