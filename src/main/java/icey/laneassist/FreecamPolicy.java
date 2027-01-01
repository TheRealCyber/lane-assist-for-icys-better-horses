package icey.laneassist;

/**
 * Pure rules for freecam support. Kept free of Minecraft types so the edge
 * cases can be unit tested.
 */
public final class FreecamPolicy {

    private FreecamPolicy() {}

    /**
     * Whether a detached camera owns the movement keys.
     *
     * <p>When the camera entity is not the player, a freecam-style mod has
     * detached it and is using W/A/S/D (and the mouse) for the camera. The one
     * exception is a freecam mod's "control player" mode, which hands the
     * movement keys back to the rider while keeping the camera detached.</p>
     */
    public static boolean cameraControlsInput(boolean cameraDetached, boolean playerControlEnabled) {
        return cameraDetached && !playerControlEnabled;
    }

    /**
     * Whether lane assist should synthesize forward movement for the ridden
     * horse this tick while a freecam controls the input keys.
     *
     * <p>It only drives while lane assist is actually steering, or while it is
     * rolling through a junction in manual mode, and only when a real gait gear
     * is selected: halt (gear 0) stays halted and never falls through to
     * Better Horses' full-speed pass-through.</p>
     */
    public static boolean shouldDriveHorse(boolean cameraControlsInput, boolean armed,
                                            boolean steering, boolean manualMode,
                                            int selectedGear) {
        if (!cameraControlsInput || !armed || selectedGear <= 0) {
            return false;
        }
        return steering || manualMode;
    }
}
