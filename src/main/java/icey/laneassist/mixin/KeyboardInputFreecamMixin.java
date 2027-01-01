package icey.laneassist.mixin;

import icey.laneassist.LaneAssistController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents Better Horses' cruise/gear forward drive from leaking into a
 * freecam camera's own {@link KeyboardInput}.
 *
 * <p>Freecam creates a separate {@code KeyboardInput} for its detached camera
 * entity while replacing {@code mc.player.input} with a dummy input. Better
 * Horses' {@code KeyboardInputMixin} does not check whether {@code this ==
 * mc.player.input}, so whenever the player is riding a geared horse it writes
 * {@code forward = true} and {@code moveVector = (0, 1)} into the camera's
 * input too - causing the freecam camera to drift forward continuously.</p>
 *
 * <p>Runs at priority 2000 (after Better Horses' default 1000) and restores
 * the real directional key state whenever this {@code KeyboardInput} is not
 * {@code mc.player.input} and a detached freecam owns the camera keys.
 * {@code jump}, {@code shift} and {@code sprint} are preserved from
 * {@code keyPresses} so Freecam's own sneak handling stays intact.
 * {@code require = 0}: degrades quietly if vanilla renames {@code tick}.</p>
 */
@Mixin(value = KeyboardInput.class, priority = 2000)
public abstract class KeyboardInputFreecamMixin extends ClientInput {

    @Shadow
    @Final
    private Options options;

    @Inject(method = "tick()V", at = @At("TAIL"), require = 0)
    private void laneAssist$keepFreecamCameraStill(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || (Object) this == mc.player.input) {
            return;
        }
        if (!LaneAssistController.isFreecamCameraActive(mc)) {
            return;
        }
        boolean forward = this.options.keyUp.isDown();
        boolean backward = this.options.keyDown.isDown();
        boolean left = this.options.keyLeft.isDown();
        boolean right = this.options.keyRight.isDown();
        boolean jump = this.keyPresses != null && this.keyPresses.jump();
        boolean shift = this.keyPresses != null && this.keyPresses.shift();
        boolean sprint = this.keyPresses != null && this.keyPresses.sprint();
        this.keyPresses = new Input(forward, backward, left, right, jump, shift, sprint);
        float y = forward == backward ? 0.0F : (forward ? 1.0F : -1.0F);
        float x = left == right ? 0.0F : (left ? 1.0F : -1.0F);
        this.moveVector = new Vec2(x, y).normalized();
    }
}
