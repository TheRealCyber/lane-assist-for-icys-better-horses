package icey.laneassist.mixin;

import icey.laneassist.ClientInputAccess;

import net.minecraft.client.player.ClientInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Lets lane assist provide the forward movement that the player's input tick
 * would normally produce.
 *
 * <p>Freecam-style mods replace the player's input with a dummy
 * {@code ClientInput}, which means Better Horses' own {@code KeyboardInput}
 * mixin no longer runs and the ridden horse stands still while the camera flies.
 * Lane assist writes the same forward key press and move vector Better Horses
 * would have written, but only when it is steering (or rolling through a
 * junction in manual mode), so the horse keeps following the lane under freecam
 * and its input is held still otherwise.</p>
 */
@Mixin(ClientInput.class)
public abstract class ClientInputMixin implements ClientInputAccess {

    @Shadow
    public Input keyPresses;

    @Shadow
    protected Vec2 moveVector;

    @Override
    public void laneAssist$setForward(boolean forward) {
        boolean shift = this.keyPresses != null && this.keyPresses.shift();
        this.keyPresses = new Input(forward, false, false, false, false, shift, false);
        this.moveVector = forward ? new Vec2(0.0F, 1.0F) : Vec2.ZERO;
    }
}
