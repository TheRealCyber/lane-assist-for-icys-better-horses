package icey.laneassist.mixin;

import icy.betterhorses.net.BhGears;
import icy.betterhorses.net.BhHorseKind;
import icy.betterhorses.net.IHorseData;
import icey.laneassist.GaitPolicy;
import icey.laneassist.LaneAssistConfig;
import icey.laneassist.LaneAssistController;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps manual W/A/S/D riding at the speed of the last selected Better Horses
 * gear. Without this, holding forward switches Better Horses to its vanilla
 * pass-through speed (full gallop) even when canter or trot is selected.
 *
 * <p>{@code require = 0} so this also degrades quietly if the vanilla method is
 * ever renamed.</p>
 */
@Mixin(AbstractHorse.class)
public abstract class AbstractHorseSpeedMixin {

    @Inject(method = "getRiddenSpeed(Lnet/minecraft/world/entity/player/Player;)F",
            at = @At("RETURN"), cancellable = true, require = 0)
    private void laneAssist$capManualSpeed(Player player, CallbackInfoReturnable<Float> cir) {
        AbstractHorse horse = (AbstractHorse) (Object) this;
        if (!BhHorseKind.managed(horse)) {
            return;
        }
        int gear = GaitPolicy.manualSpeedCapGear(
                LaneAssistConfig.get().capManualSpeedToGear,
                IHorseData.of(horse).bh_getGaitGear(), BhGears.TOP_GEAR);
        if (gear <= 0) {
            // Rolling manual mode at a junction: the horse is deliberately held
            // at walk gear by lane assist, so cap to walk even if the selected
            // (stored) gait gear is higher - otherwise W reads as a full-speed
            // pass-through while the HUD claims a cap. resumeGear is the gear
            // restored afterwards.
            int resume = LaneAssistController.INSTANCE.resumeGearForCap();
            if (resume > 0) {
                float speed = cir.getReturnValueF();
                float capped = BhGears.riddenSpeed(resume, speed);
                if (capped < speed) {
                    cir.setReturnValue(capped);
                }
            }
            return;
        }
        float speed = cir.getReturnValueF();
        float capped = BhGears.riddenSpeed(gear, speed);
        if (capped < speed) {
            cir.setReturnValue(capped);
        }
    }
}
