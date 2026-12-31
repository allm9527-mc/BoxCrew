package boxcrew;

import com.google.gson.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public final class BoxCrew implements ModInitializer {
    static final Gson JSON=new GsonBuilder().disableHtmlEscaping().create();
    record Wire(String data) implements CustomPacketPayload {
        static final Type<Wire> ID=new Type<>(Identifier.fromNamespaceAndPath("boxcrew","dispatch_v1"));
        public Type<Wire> type(){return ID;}
    }
    record HubWire(String data) implements CustomPacketPayload {
        static final Type<HubWire> ID=new Type<>(Identifier.fromNamespaceAndPath("boxcrew","hub_v1"));
        public Type<HubWire> type(){return ID;}
    }
    record FleetWire(String data) implements CustomPacketPayload {
        static final Type<FleetWire> ID=new Type<>(Identifier.fromNamespaceAndPath("boxcrew","fleet_v1"));
        public Type<FleetWire> type(){return ID;}
    }
    record Message(String op,Order order){}
    @Override public void onInitialize(){
        Access.register();
        var fleet=ByteBufCodecs.stringUtf8(30000).map(FleetWire::new,FleetWire::data);
        PayloadTypeRegistry.serverboundPlay().register(FleetWire.ID,fleet);
        PayloadTypeRegistry.clientboundPlay().register(FleetWire.ID,fleet);
        ServerPlayNetworking.registerGlobalReceiver(FleetWire.ID,(pkt,ctx)->Fleet.receive(ctx.player(),pkt.data()));
        var hub=ByteBufCodecs.stringUtf8(30000).map(HubWire::new,HubWire::data);
        PayloadTypeRegistry.serverboundPlay().register(HubWire.ID,hub);
        PayloadTypeRegistry.clientboundPlay().register(HubWire.ID,hub);
        ServerPlayNetworking.registerGlobalReceiver(HubWire.ID,(wire,ctx)->Hub.receive(ctx.player(),wire.data()));
        ServerLifecycleEvents.SERVER_STARTED.register(Hub::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(s->{if(Hub.current!=null)Hub.current.close();});
        ServerPlayConnectionEvents.DISCONNECT.register((handler,s)->Hub.disconnect(handler.player));
        var codec=ByteBufCodecs.stringUtf8(30000).map(Wire::new,Wire::data);
        PayloadTypeRegistry.serverboundPlay().register(Wire.ID,codec);
        PayloadTypeRegistry.clientboundPlay().register(Wire.ID,codec);
        ServerPlayNetworking.registerGlobalReceiver(Wire.ID,(wire,ctx)->Bridge.receive(ctx.player(),wire.data()));
        ServerTickEvents.END_SERVER_TICK.register(Bridge::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s->Bridge.clear());
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((s,m,ok)->Bridge.reload());
    }
}
