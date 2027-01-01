package icey.laneassist;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Method;

/**
 * Optional soft compatibility with the Freecam mod ({@code net.xolt.freecam},
 * mod id {@code freecam}). When its "Control Player" mode is on, W/A/S/D
 * really do drive the rider even though the camera stays detached, so lane
 * assist must keep treating them as manual input.
 *
 * <p>Everything else is handled generically by checking whether the camera
 * entity is still the player, so no freecam mod is required (and none is
 * compiled against). A missing class or method simply degrades to the generic
 * detached-camera behaviour.</p>
 */
public final class FreecamCompat {

    private static final boolean FREECAM_LOADED =
            FabricLoader.getInstance().isModLoaded("freecam");
    private static Method playerControlEnabledMethod;
    private static boolean resolved;

    private FreecamCompat() {}

    /** Whether Freecam's "Control Player" mode is active (false when Freecam is absent). */
    public static boolean isPlayerControlEnabled() {
        if (!FREECAM_LOADED) {
            return false;
        }
        if (!resolved) {
            resolved = true;
            try {
                playerControlEnabledMethod = Class.forName("net.xolt.freecam.Freecam")
                        .getMethod("isPlayerControlEnabled");
            } catch (Throwable ignored) {
                playerControlEnabledMethod = null;
            }
        }
        if (playerControlEnabledMethod == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(playerControlEnabledMethod.invoke(null));
        } catch (Throwable ignored) {
            // Freecam changed its API: fall back to treating the camera as
            // owning the movement keys.
            playerControlEnabledMethod = null;
            return false;
        }
    }
}
