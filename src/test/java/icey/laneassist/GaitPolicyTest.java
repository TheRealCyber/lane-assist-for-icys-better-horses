package icey.laneassist;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GaitPolicyTest {

    private static final int TOP = 4;

    @Test
    void topGearIsBlockedOnlyWhenArmedAndDangerousModeIsOff() {
        assertTrue(GaitPolicy.mustDropFromTopGear(true, false, TOP, TOP));
        assertTrue(GaitPolicy.mustDropFromTopGear(true, false, TOP + 1, TOP));
        assertFalse(GaitPolicy.mustDropFromTopGear(true, false, TOP - 1, TOP));
        assertFalse(GaitPolicy.mustDropFromTopGear(true, true, TOP, TOP));
        assertFalse(GaitPolicy.mustDropFromTopGear(false, false, TOP, TOP));
    }

    @Test
    void dangerousModeOffCapsGearOneStepBelowTop() {
        assertEquals(3, GaitPolicy.maxAllowedGear(false, TOP));
        assertEquals(TOP, GaitPolicy.maxAllowedGear(true, TOP));
        assertEquals(0, GaitPolicy.maxAllowedGear(false, 0));
        assertEquals(0, GaitPolicy.maxAllowedGear(true, 0));
    }

    @Test
    void manualSpeedCapUsesTheSelectedGaitGear() {
        assertEquals(3, GaitPolicy.manualSpeedCapGear(true, 3, TOP));
        assertEquals(TOP, GaitPolicy.manualSpeedCapGear(true, TOP, TOP));
        assertEquals(0, GaitPolicy.manualSpeedCapGear(false, 3, TOP));
        assertEquals(0, GaitPolicy.manualSpeedCapGear(true, 0, TOP));
        assertEquals(0, GaitPolicy.manualSpeedCapGear(true, -1, TOP));
        assertEquals(0, GaitPolicy.manualSpeedCapGear(true, TOP + 1, TOP));
    }

    @Test
    void capAppliesOnlyWhenEnabledAndAboveHalt() {
        assertFalse(GaitPolicy.capApplies(true, 0));
        assertFalse(GaitPolicy.capApplies(true, -1));
        assertFalse(GaitPolicy.capApplies(false, 1));
        assertTrue(GaitPolicy.capApplies(true, 1));
        assertTrue(GaitPolicy.capApplies(true, TOP));
    }

    @Test
    void autoWalkSuppressionOnlyWhenAutoWalkIsOffAndNoRealForwardOrBackwardKey() {
        // Auto-walk on: never suppress, gearing walks by itself.
        assertFalse(GaitPolicy.suppressAutoWalk(true, true, true, false, false));
        assertFalse(GaitPolicy.suppressAutoWalk(true, true, true, true, false));
        // Auto-walk off, standing still: suppress so the horse does not walk.
        assertTrue(GaitPolicy.suppressAutoWalk(false, true, true, false, false));
        // Holding W or S is real driving: let Better Horses pass through.
        assertFalse(GaitPolicy.suppressAutoWalk(false, true, true, true, false));
        assertFalse(GaitPolicy.suppressAutoWalk(false, true, true, false, true));
        // Not riding / no horse: nothing to suppress.
        assertFalse(GaitPolicy.suppressAutoWalk(false, false, true, false, false));
        assertFalse(GaitPolicy.suppressAutoWalk(false, true, false, false, false));
    }

    @Test
    void commitGearUsesTrotForNudgesAndWalkOtherwiseWithoutSpeedingUp() {
        // Auto-picked junction always drops to walk.
        assertEquals(1, GaitPolicy.commitGear(false, 3, 2, 1, 4));
        assertEquals(1, GaitPolicy.commitGear(false, 4, 2, 1, 4));
        // Saved nudge uses target gear (trot=2), never exceeding resumeGear or maxGear.
        assertEquals(2, GaitPolicy.commitGear(true, 4, 2, 1, 4));
        assertEquals(2, GaitPolicy.commitGear(true, 3, 2, 1, 4));
        assertEquals(1, GaitPolicy.commitGear(true, 1, 2, 1, 4));
        // Keep (0) preserves resume gear up to maxGear.
        assertEquals(3, GaitPolicy.commitGear(true, 3, 0, 1, 4));
        assertEquals(2, GaitPolicy.commitGear(true, 4, 0, 1, 2));
    }

    @Test
    void smartGallopHoldsBackWhenNotOpenOrNearJunction() {
        assertFalse(GaitPolicy.shouldHoldBackGallop(false, false, true));
        assertFalse(GaitPolicy.shouldHoldBackGallop(true, true, false));
        assertTrue(GaitPolicy.shouldHoldBackGallop(true, false, false));
        assertTrue(GaitPolicy.shouldHoldBackGallop(true, true, true));
    }

    @Test
    void betterCorneringKeepsSpeedHighAndOnlyWalksOnNarrowHairpinsOrSevereDrops() {
        // Gentle bend: keeps speed.
        assertEquals(3, GaitPolicy.cornerMaxGear(3, 20.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        assertEquals(4, GaitPolicy.cornerMaxGear(4, 25.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        // Medium bend: drops at most 1 gear, floored at trot (never walk).
        assertEquals(3, GaitPolicy.cornerMaxGear(4, 40.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        assertEquals(2, GaitPolicy.cornerMaxGear(3, 40.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        assertEquals(2, GaitPolicy.cornerMaxGear(2, 40.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        // Sharp turn (open): drops to trot.
        assertEquals(2, GaitPolicy.cornerMaxGear(4, 70.0F, 32.0D, 60.0D, false, 0.0D, 1, 2));
        // Sharp narrow turn or severe drop: allows walk.
        assertEquals(1, GaitPolicy.cornerMaxGear(3, 70.0F, 32.0D, 60.0D, true, 0.0D, 1, 2));
        assertEquals(1, GaitPolicy.cornerMaxGear(3, 10.0F, 32.0D, 60.0D, false, 2.2D, 1, 2));
        // Moderate steep drop: drops to trot.
        assertEquals(2, GaitPolicy.cornerMaxGear(3, 10.0F, 32.0D, 60.0D, false, 1.6D, 1, 2));
    }

    @Test
    void gaitNamesMatchBetterHorsesTranslationKeys() {
        assertEquals("walk", GaitPolicy.gaitName(1));
        assertEquals("trot", GaitPolicy.gaitName(2));
        assertEquals("canter", GaitPolicy.gaitName(3));
        assertEquals("gallop", GaitPolicy.gaitName(4));
        assertEquals("halt", GaitPolicy.gaitName(0));
        assertEquals("halt", GaitPolicy.gaitName(-3));
    }
}
