package boxcrew.mixins;
import boxcrew.Client;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class AttackMixin {
    // The normal no-button path calls stopDestroyBlock each tick. The executor is
    // already advancing the break action for exactly its own shulker at this point.
    @Inject(method="continueAttack(Z)V",at=@At("HEAD"),cancellable=true)
    private void boxcrew$guardPickup(boolean held, CallbackInfo ci){
        if(Client.recoveringBox())ci.cancel();
    }
}
