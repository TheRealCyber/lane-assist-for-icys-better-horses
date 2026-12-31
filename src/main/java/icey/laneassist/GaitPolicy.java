package icey.laneassist;

/**
 * Pure gear rules for lane assist. Kept free of Minecraft types so the edge
 * cases can be unit tested.
 */
public final class GaitPolicy {

    private GaitPolicy() {}

    /**
     * Whether the horse is in the top gear (gallop) while it must not be.
     *
     * <p>With Dangerous Mode off, lane assist never allows the top gear: the
     * controller drops the horse one gear (to canter) and tells the rider.</p>
     */
    public static boolean mustDropFromTopGear(boolean armed, boolean dangerousMode,
                                              int gaitGear, int topGear) {
        return armed && !dangerousMode && gaitGear >= topGear;
    }

    /**
     * Highest gear lane assist allows. With Dangerous Mode off the top gear is
     * reserved, so the cap is one below it (canter when gallop is top gear).
     */
    public static int maxAllowedGear(boolean dangerousMode, int topGear) {
        return dangerousMode ? topGear : Math.max(0, topGear - 1);
    }

    /**
     * Gear whose speed should cap manual W/A/S/D riding, or 0 when no cap
     * applies. Better Horses reports the selected gear as the gait gear even
     * while manual input temporarily passes the applied gear through as 0.
     */
    public static int manualSpeedCapGear(boolean capEnabled, int gaitGear, int topGear) {
        if (!capEnabled) {
            return 0;
        }
        return gaitGear > 0 && gaitGear <= topGear ? gaitGear : 0;
    }

    /**
     * Whether the manual speed cap / server gear re-apply should engage for a
     * selected gear. Halt (0) is deliberately uncapped: with no gear selected
     * the rider is in plain vanilla manual riding and full speed is allowed.
     * Any selected gear (walk..top) caps to that gear while a key is held.
     */
    public static boolean capApplies(boolean capEnabled, int selectedGear) {
        return capEnabled && selectedGear > 0;
    }

    /**
     * Whether Better Horses' gear tick must be forced into its pass-through
     * path because auto-walk-with-gear is off. With auto-walk off, gearing
     * only sets the speed cap: unless the rider is actually holding forward
     * or backward, Better Horses must not apply the selected gear nor force
     * a forward impulse, so the horse stands still. Pressing A/D alone also
     * counts as "not driving" here, so steering in place cannot start a walk.
     */
    public static boolean suppressAutoWalk(boolean autoWalkEnabled, boolean riding, boolean hasHorse,
                                           boolean forward, boolean backward) {
        return !autoWalkEnabled && riding && hasHorse && !forward && !backward;
    }

    /** Lower-case gait name for the HUD badge and action-bar messages. */
    public static String gaitName(int gear) {
        return switch (gear) {
            case 1 -> "walk";
            case 2 -> "trot";
            case 3 -> "canter";
            case 4 -> "gallop";
            default -> "halt";
        };
    }
}
