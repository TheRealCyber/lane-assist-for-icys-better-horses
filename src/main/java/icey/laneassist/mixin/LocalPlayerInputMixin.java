package icey.laneassist.mixin;

import icey.laneassist.LaneAssistController;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs right after the local player's input tick so freecam support can supply
 * forward movement to the ridden horse before vanilla applies the input.
 *
 * <p>{@code require = 0}: a vanilla rename simply degrades freecam support.</p>
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerInputMixin {

    @Inject(method = "aiStep",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/ClientInput;tick()V",
                    shift = At.Shift.AFTER),
            require = 0)
    private void laneAssist$applyFreecamDrive(CallbackInfo ci) {
        LaneAssistController.INSTANCE.applyFreecamDrive((LocalPlayer) (Object) this);
    }
}
