package icey.laneassist;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FreecamPolicyTest {

    @Test
    void onlyADetachedCameraWithoutPlayerControlOwnsTheMovementKeys() {
        assertTrue(FreecamPolicy.cameraControlsInput(true, false));
        // Freecam's "Control Player" mode keeps the camera detached but hands
        // W/A/S/D back to the rider.
        assertFalse(FreecamPolicy.cameraControlsInput(true, true));
        // Normal riding / F5: the camera entity is still the player.
        assertFalse(FreecamPolicy.cameraControlsInput(false, false));
        assertFalse(FreecamPolicy.cameraControlsInput(false, true));
    }

    @Test
    void drivesOnlyWhileLaneAssistIsSteeringOrInManualModeWithAGear() {
        assertTrue(FreecamPolicy.shouldDriveHorse(true, true, true, false, 3));
        assertTrue(FreecamPolicy.shouldDriveHorse(true, true, false, true, 1));
        // Halt (0) must never be driven: gear 0 is Better Horses' full-speed
        // pass-through, not a lane speed.
        assertFalse(FreecamPolicy.shouldDriveHorse(true, true, true, false, 0));
        assertFalse(FreecamPolicy.shouldDriveHorse(true, true, false, true, 0));
        // Disarmed or not steering/manual: leave the horse alone.
        assertFalse(FreecamPolicy.shouldDriveHorse(true, false, true, false, 3));
        assertFalse(FreecamPolicy.shouldDriveHorse(true, true, false, false, 3));
        // No camera input control (normal play / Control Player): lane assist
        // relies on the normal input path, not on synthesized forward input.
        assertFalse(FreecamPolicy.shouldDriveHorse(false, true, true, false, 3));
    }
}
