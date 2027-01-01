package icey.laneassist;

/**
 * Mixed into {@code net.minecraft.client.player.ClientInput} so lane assist can
 * supply forward movement while a freecam mod owns the player's input.
 */
public interface ClientInputAccess {

    /** Set (or clear) a synthetic forward key press and move vector. */
    void laneAssist$setForward(boolean forward);
}
