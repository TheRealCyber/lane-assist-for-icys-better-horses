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

    /**
     * Target gear when committing through a junction.
     *
     * <p>Unmemorised auto-picked junctions slow down to {@code walkGear}.
     * Saved/learnt nudges use {@code nudgeTargetGear} (default trot; {@code 0}
     * keeps the rider's current gear), never speeding up past
     * {@code resumeGear} or {@code maxGear}.</p>
     */
    public static int commitGear(boolean usedNudge, int resumeGear, int nudgeTargetGear,
                                 int walkGear, int maxGear) {
        int safeResume = Math.max(0, resumeGear);
        int safeMax = Math.max(0, maxGear);
        if (!usedNudge) {
            return Math.min(safeResume, Math.min(Math.max(1, walkGear), safeMax));
        }
        if (nudgeTargetGear <= 0) {
            return Math.min(safeResume, safeMax);
        }
        return Math.min(safeResume, Math.min(nudgeTargetGear, safeMax));
    }

    /**
     * Whether gallop (top gear) should be held back to one gear below top
     * because smart gallop is on and the stretch ahead is not open and straight
     * (or a junction is ahead).
     */
    public static boolean shouldHoldBackGallop(boolean smartGallop, boolean openStraightAhead,
                                               boolean junctionAhead) {
        return smartGallop && (!openStraightAhead || junctionAhead);
    }

    /**
     * Confident tiered corner speed limit for Better Cornering.
     *
     * <p>Returns the maximum gear steps down (0, 1, or 2) and minimum floor
     * gear for a smoothed bend angle, narrow obstacle clearance, and steep
     * drop ahead:
     * <ul>
     *   <li>Gentle bend (&lt; {@code mediumAngle}): keep full speed.</li>
     *   <li>Medium bend ({@code mediumAngle}..{@code sharpAngle}): drop at most
     *       1 gear, floored at trot (never walk).</li>
     *   <li>Sharp/hairpin (&gt; {@code sharpAngle}) or steep drop: allow trot,
     *       or walk when the sharp turn is also narrow or the drop is severe.</li>
     * </ul></p>
     */
    public static int cornerMaxGear(int baseGear, float bendDeg, double mediumAngle,
                                    double sharpAngle, boolean narrowTurn, double dropAhead,
                                    int walkGear, int trotGear) {
        if (baseGear <= walkGear) {
            return Math.max(0, baseGear);
        }
        if (dropAhead >= 2.0D || (bendDeg > sharpAngle && narrowTurn)) {
            return walkGear;
        }
        if (bendDeg > sharpAngle || dropAhead >= 1.5D || (narrowTurn && bendDeg >= mediumAngle)) {
            return Math.min(baseGear, trotGear);
        }
        if (bendDeg >= mediumAngle) {
            return Math.min(baseGear, Math.max(trotGear, baseGear - 1));
        }
        return baseGear;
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
