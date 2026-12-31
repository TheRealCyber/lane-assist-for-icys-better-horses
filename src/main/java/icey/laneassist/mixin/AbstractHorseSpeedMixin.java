package icey.laneassist.mixin;

import icy.betterhorses.net.BhGears;
import icy.betterhorses.net.BhHorseKind;
import icy.betterhorses.net.IHorseData;
import icey.laneassist.GaitPolicy;
import icey.laneassist.LaneAssistConfig;
import icey.laneassist.LaneAssistController;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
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

    private static final Identifier CAP_MODIFIER = LaneAssistController.MANUAL_SPEED_CAP_ID;

    @Inject(method = "getRiddenSpeed(Lnet/minecraft/world/entity/player/Player;)F",
            at = @At("HEAD"), require = 0)
    private void laneAssist$syncCapModifier(Player player, CallbackInfoReturnable<Float> cir) {
        AbstractHorse horse = (AbstractHorse) (Object) this;
        if (!BhHorseKind.managed(horse)) {
            return;
        }
        // Update BEFORE vanilla reads MOVEMENT_SPEED so shifting from a gear
        // down to halt removes the modifier on the very first tick W is pressed.
        updateCapModifier(horse);
    }

    @Inject(method = "getRiddenSpeed(Lnet/minecraft/world/entity/player/Player;)F",
            at = @At("RETURN"), cancellable = true, require = 0)
    private void laneAssist$capManualSpeed(Player player, CallbackInfoReturnable<Float> cir) {
        AbstractHorse horse = (AbstractHorse) (Object) this;
        if (!BhHorseKind.managed(horse)) {
            return;
        }
        int gear = GaitPolicy.manualSpeedCapGear(
                LaneAssistConfig.get().capManualSpeedToGear,
                LaneAssistController.INSTANCE.selectedGear(horse), BhGears.TOP_GEAR);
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
            laneAssist$logCapOnce(horse, gear, speed, capped);
        }
    }

    private static int laneAssist$loggedCapHorse = Integer.MIN_VALUE;
    private static int laneAssist$loggedCapGear = -1;

    private static void laneAssist$logCapOnce(AbstractHorse horse, int gear, float before, float after) {
        if (horse.getId() == laneAssist$loggedCapHorse && gear == laneAssist$loggedCapGear) {
            return;
        }
        laneAssist$loggedCapHorse = horse.getId();
        laneAssist$loggedCapGear = gear;
        icey.laneassist.LaneAssistForIcys.LOGGER.info(
                "[lane] speed cap engaged: gear={} {} -> {}", gear, before, after);
    }

    /** Apply/remove the transient MOVEMENT_SPEED cap modifier for the current cap gear. */
    private static void updateCapModifier(AbstractHorse horse) {
        AttributeInstance speedAttr = horse.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speedAttr == null) {
            return;
        }
        // Only during manual pass-through (movement key held): during geared
        // cruise Better Horses scales the speed itself, and pinning the
        // attribute there would double-scale it. Halt stays uncapped.
        if (!LaneAssistController.INSTANCE.manualKeyDown(horse)) {
            speedAttr.removeModifier(CAP_MODIFIER);
            return;
        }
        int gear = GaitPolicy.manualSpeedCapGear(
                LaneAssistConfig.get().capManualSpeedToGear,
                LaneAssistController.INSTANCE.selectedGear(horse), BhGears.TOP_GEAR);
        if (!GaitPolicy.capApplies(LaneAssistConfig.get().capManualSpeedToGear, gear)) {
            gear = LaneAssistController.INSTANCE.resumeGearForCap();
        }
        AttributeModifier existing = null;
        for (AttributeModifier modifier : speedAttr.getModifiers()) {
            if (CAP_MODIFIER.equals(modifier.id())) {
                existing = modifier;
                break;
            }
        }
        if (gear <= 0) {
            if (existing != null) {
                speedAttr.removeModifier(CAP_MODIFIER);
            }
            return;
        }
        // Cap = gear speed fraction of the unmodified attribute base. Vanilla
        // getRiddenSpeed returns getAttributeValue (base + modifiers), and
        // BH's own speed handler then applies riddenSpeed(gear, value) on top
        // during geared cruise - so keep this modifier's amount as the
        // absolute gear speed using the *base* value, recomputed each call.
        double base = Math.max(0.0D, speedAttr.getBaseValue());
        double capValue = Math.min(base, BhGears.riddenSpeed(gear, (float) base));
        double amount = capValue - base;
        if (existing != null && Math.abs(existing.amount() - amount) < 1.0E-6D) {
            return;
        }
        if (existing != null) {
            speedAttr.removeModifier(CAP_MODIFIER);
        }
        speedAttr.addTransientModifier(new AttributeModifier(
                CAP_MODIFIER, amount, AttributeModifier.Operation.ADD_VALUE));
    }
}
