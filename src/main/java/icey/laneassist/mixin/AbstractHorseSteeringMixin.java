package icey.laneassist.mixin;

import icey.laneassist.LaneAssistController;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fallback steering hook on vanilla {@link AbstractHorse#getRiddenRotation}
 * for vanilla servers (where Better Horses isn't installed server-side) and
 * unmanaged {@code AbstractHorse} mounts.
 *
 * <p>Returns immediately when Better Horses steering is active so there is
 * never a double override. {@code require = 0}: degrades quietly if vanilla
 * renames the method.</p>
 */
@Mixin(AbstractHorse.class)
public abstract class AbstractHorseSteeringMixin {

    @Inject(method = "getRiddenRotation(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/phys/Vec2;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void laneAssist$overrideVanillaRotation(LivingEntity rider, CallbackInfoReturnable<Vec2> cir) {
        AbstractHorse horse = (AbstractHorse) (Object) this;
        if (!horse.level().isClientSide()) {
            return;
        }
        Float yaw = LaneAssistController.INSTANCE.vanillaSteerYaw(horse);
        if (yaw != null) {
            cir.setReturnValue(new Vec2(0.0F, yaw));
        }
    }
}
