package icey.laneassist.mixin;

import icy.betterhorses.net.client.HorseGearController;
import icey.laneassist.LaneAssistController;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Auto-walk-with-gear, off state.
 *
 * <p>Better Horses auto-walks by applying the selected gear whenever no
 * movement key is held: its input handler calls
 * {@code HorseGearController.tick(riding, horse, forward, backward)} and, on
 * a GEARED result, forces a forward impulse. Feeding it {@code forward=true}
 * flips it to pass-through (applied gear 0, no forced impulse), so the horse
 * stands still; the rider's real keypresses still drive manually, capped by
 * the speed cap.</p>
 *
 * <p>Targets Better Horses' own {@code HorseGearController} class (not its
 * KeyboardInput mixin, which cannot be targeted) and re-enters {@code tick}
 * with {@code forward=true} when suppression applies. The re-entry sees
 * {@code forward=true}, so it runs the normal pass-through path and never
 * recurses. Because the hook is on the controller method itself it applies
 * regardless of mixin ordering, and there is exactly one gear write per tick
 * - no alternating-payload fight with an end-tick handler.</p>
 *
 * <p>{@code require = 0}: a BH rename degrades to always-auto-walk.</p>
 */
@Mixin(HorseGearController.class)
public abstract class BhGearTickMixin {

    @Inject(method = "tick(ZLnet/minecraft/world/entity/animal/equine/AbstractHorse;ZZ)"
            + "Licy/betterhorses/net/client/HorseGearController$Output;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void laneAssist$suppressAutoWalk(boolean riding, AbstractHorse horse, boolean forward, boolean backward,
                                             CallbackInfoReturnable<HorseGearController.Output> cir) {
        Minecraft mc = Minecraft.getInstance();
        if (LaneAssistController.isFreecamCameraActive(mc)) {
            // While a detached freecam owns the movement keys, FreeCamera's
            // own KeyboardInput ticks Better Horses' gear controller with
            // camera flight keys. Return PASS_THROUGH without altering the
            // horse's selected gear so camera movement cannot affect it or
            // drive the camera.
            cir.setReturnValue(HorseGearController.Output.PASS_THROUGH);
            return;
        }
        if (LaneAssistController.INSTANCE.suppressAutoWalk(riding, horse, forward, backward)) {
            // Apply gear 0 directly without touching selectedGear so reverse
            // gear (-1) is preserved instead of being cleared by a fake
            // forward=true re-entry. Fall back to re-entry if BH changed.
            if (LaneAssistController.INSTANCE.applyAutoWalkPassThrough(horse)) {
                cir.setReturnValue(HorseGearController.Output.PASS_THROUGH);
            } else {
                cir.setReturnValue(HorseGearController.INSTANCE.tick(riding, horse, true, backward));
            }
        }
    }
}
