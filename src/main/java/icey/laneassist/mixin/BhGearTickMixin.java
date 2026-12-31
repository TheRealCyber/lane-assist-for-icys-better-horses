package icey.laneassist.mixin;

import icy.betterhorses.net.client.HorseGearController;
import icey.laneassist.LaneAssistController;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Auto-walk-with-gear, off state.
 *
 * <p>Better Horses auto-walks by applying the selected gear whenever no
 * movement key is held: its input handler (merged into vanilla
 * {@link KeyboardInput} by BH's own mixin) calls
 * {@code HorseGearController.tick(riding, horse, forward, backward)} and, on
 * a GEARED result, forces a forward impulse. Feeding it {@code forward=true}
 * flips it to pass-through (applied gear 0, no forced impulse), so the horse
 * stands still; the rider's real keypresses still drive manually, capped by
 * the speed cap. Redirecting the call inside BH's handler means exactly one
 * gear write per tick - no alternating-payload fight with an end-tick
 * handler.</p>
 *
 * <p>Targets the vanilla class (Mixin cannot target another mixin), at high
 * priority so it applies after BH's mixin has merged the call in.
 * {@code require = 0}: a BH rename degrades to always-auto-walk.</p>
 */
@Mixin(value = KeyboardInput.class, priority = 2000)
public abstract class BhGearTickMixin {

    @Redirect(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Licy/betterhorses/net/client/HorseGearController;->tick("
                            + "ZLnet/minecraft/world/entity/animal/equine/AbstractHorse;ZZ)"
                            + "Licy/betterhorses/net/client/HorseGearController$Output;"),
            require = 0)
    private HorseGearController.Output laneAssist$gearTick(boolean riding, AbstractHorse horse,
                                                           boolean forward, boolean backward) {
        boolean effectiveForward = forward || LaneAssistController.INSTANCE.suppressAutoWalk();
        return HorseGearController.INSTANCE.tick(riding, horse, effectiveForward, backward);
    }
}
