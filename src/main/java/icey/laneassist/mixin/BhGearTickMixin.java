package icey.laneassist.mixin;

import icy.betterhorses.net.client.HorseGearController;
import icey.laneassist.LaneAssistController;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Auto-walk-with-gear, off state.
 *
 * <p>Better Horses auto-walks by applying the selected gear whenever no
 * movement key is held: in its input handler it calls
 * {@code HorseGearController.tick(riding, horse, forward, backward)} and, on
 * a GEARED result, forces a forward impulse. Feeding it {@code forward=true}
 * flips it to pass-through (applied gear 0, no forced impulse), so the horse
 * stands still; the rider's real keypresses still drive manually, capped by
 * the speed cap. This runs *inside* BH's own tick call - exactly one gear
 * write per tick - instead of fighting it from our end-tick handler (which
 * alternated applied 1/0 payloads and bolted at full speed).</p>
 *
 * <p>{@code require = 0}: a BH rename degrades to always-auto-walk.</p>
 */
@Mixin(value = HorseGearController.class, remap = false)
public abstract class BhGearTickMixin {

    @ModifyVariable(method = "tick(ZLnet/minecraft/world/entity/animal/equine/AbstractHorse;ZZ)"
            + "Licy/betterhorses/net/client/HorseGearController$Output;",
            at = @At("HEAD"), argsOnly = true, index = 2, require = 0)
    private boolean laneAssist$fakeForward(boolean forward, AbstractHorse horse) {
        return forward || LaneAssistController.INSTANCE.suppressAutoWalk();
    }
}
