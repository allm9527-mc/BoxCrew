package boxcrew.mixins;

import boxcrew.BoxView;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractContainerScreen.class)
abstract class HudMixin {
    @Shadow protected Slot hoveredSlot;

    @Inject(method="extractTooltip",at=@At("HEAD"),cancellable=true)
    private void boxcrew$preview(GuiGraphicsExtractor g,int x,int y,CallbackInfo ci){
        if(BoxView.draw(g,hoveredSlot,x,y))ci.cancel();
    }

    @Inject(method="keyPressed",at=@At("HEAD"),cancellable=true)
    private void boxcrew$open(KeyEvent key,CallbackInfoReturnable<Boolean> cir){
        if(BoxView.key(hoveredSlot,key))cir.setReturnValue(true);
    }
}
