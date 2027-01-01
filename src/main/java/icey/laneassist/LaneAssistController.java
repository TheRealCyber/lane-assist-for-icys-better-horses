package icey.laneassist;

import icy.betterhorses.net.BhGears;
import icy.betterhorses.net.BhHorseKind;
import icy.betterhorses.net.IHorseData;
import icy.betterhorses.net.client.HorseGearController;
import icy.betterhorses.net.network.HorseGearPayload;
import icey.laneassist.path.IntersectionScanner;
import icey.laneassist.path.LaneFollower;
import icey.laneassist.path.LanePath;
import icey.laneassist.path.ManualPathPolicy;
import icey.laneassist.path.PathProbe;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-side lane assist state machine.
 *
 * <p>Cruise follows the lane. Real junctions are handed to
 * {@link IntersectionScanner}: the horse slows to walk, commits to the longest
 * road when there is a clear winner, or - when the roads stay tied - keeps
 * walking in manual mode so the rider can steer onto a road; lane assist snaps
 * back on as soon as it picks the lane up again.</p>
 *
 * <p>With Dangerous Mode off, lane assist never allows the top gear (gallop):
 * it drops the horse to canter and shows a short message instead.</p>
 */
public final class LaneAssistController {

    public static final LaneAssistController INSTANCE = new LaneAssistController();
    public static final net.minecraft.resources.Identifier MANUAL_SPEED_CAP_ID =
            net.minecraft.resources.Identifier.fromNamespaceAndPath(
                    "lane_assist_for_icys_better_horses", "manual_speed_cap");

    private static final int NO_HORSE = Integer.MIN_VALUE;
    private static final int WALK_GEAR = 1;
    /** How close (blocks) the horse walks to a doubtful junction before handing steering over. */
    private static final double STOP_DISTANCE = 2.5D;
    /** How far from a scanned junction the remember-junction key still applies. */
    private static final double JUNCTION_REMEMBER_RANGE = 32.0D;

    private enum Phase { NONE, APPROACH, COMMITTED, MANUAL }

    private int horseId = NO_HORSE;
    private boolean armed;
    private boolean engaged;
    private boolean hasSteerYaw;
    private float steerYaw;
    private int graceTicks;

    // Corner gear management.
    private int cornerShiftDown;
    private int cornerTicks;
    private int straightTicks;
    private int shiftCooldown;
    private int expectedGait = -1;
    private boolean smartGallopHeldBack;
    private boolean lastJunctionAhead;

    // Mode tracking (vanilla servers / unmanaged horses, and attached carts).
    private boolean vanillaMode;
    private CartPolicy.CartKind activeCartKind = CartPolicy.CartKind.NONE;
    private boolean lastApplyUsedNudge;

    // Intersection handling.
    private Phase phase = Phase.NONE;
    private IntersectionScanner.Scan activeScan;
    private IntersectionScanner.Scan approachScan;
    private LanePath.GridPos approachJunction;
    private IntersectionScanner.Junction manualJunction;
    private int resumeGear = -1;
    private int approachGear = -1;
    private int walkTicks;
    private double resolvedX;
    private double resolvedZ;
    private boolean hasResolved;
    private boolean suppressLockedMessage;

    // Nudge HUD notice (left side of hotbar, auto-expires).
    public record NudgeNotice(boolean learnt, String detailKey, Object[] detailArgs, long expiresAtMs) {}
    private static final long NUDGE_NOTICE_DURATION_MS = 4500L;
    private NudgeNotice nudgeNotice;
    private String activeBridgeNudgeKey;

    // Rider manual control and diagnostics.
    private boolean riderControl;
    private boolean freecamInputDriven;
    private boolean vanillaInputDriven;
    private IntersectionScanner.Scan lastSeenScan;
    private String lastScanLine;

    // Nudge learning.
    private LanePath.GridPos manualEntryJunction;
    private IntersectionScanner.Scan manualScan;
    private float manualEntryYaw;
    private boolean manualEntryCaptured;
    private LanePath.GridPos yieldEntryJunction;
    private IntersectionScanner.Scan yieldScan;
    private float yieldEntryYaw;
    private boolean yieldEntryCaptured;
    private final List<int[]> traverseCells = new ArrayList<>();
    private LanePath.GridPos traverseStart;
    private boolean traverseActive;
    private boolean traverseSawPathMiss;

    // Stuck detection.
    private double lastMoveX;
    private double lastMoveZ;
    private int stillTicks;

    private LaneAssistController() {}

    /** Yaw override for Better Horses' steering mixin, or {@code null}. */
    public @Nullable Float steerYaw(AbstractHorse horse) {
        if (vanillaMode || !engaged || phase == Phase.MANUAL || horse.getId() != horseId || !hasSteerYaw) {
            return null;
        }
        return steerYaw;
    }

    /** Yaw override for vanilla {@code AbstractHorse.getRiddenRotation}, or {@code null}. */
    public @Nullable Float vanillaSteerYaw(AbstractHorse horse) {
        if (!vanillaMode || !engaged || phase == Phase.MANUAL || horse.getId() != horseId || !hasSteerYaw) {
            return null;
        }
        return steerYaw;
    }

    public boolean isVanillaMode() {
        return vanillaMode;
    }

    public CartPolicy.CartKind activeCartKind() {
        return activeCartKind;
    }

    public boolean isArmed() {
        return armed;
    }

    public boolean isManualMode() {
        return phase == Phase.MANUAL;
    }

    /** True while steering was handed back to the rider by pressing W/A/S/D. */
    public boolean isRiderControl() {
        return riderControl;
    }

    /** True while lane assist is actively steering along the lane (HUD "Active"). */
    public boolean isSteering() {
        return engaged && phase != Phase.MANUAL && hasSteerYaw;
    }

    /** True while lane assist is synthetically driving the horse under a detached freecam. */
    public boolean isFreecamDriving() {
        return freecamInputDriven;
    }

    /** Active left-side nudge notification, or {@code null} once expired. */
    public @Nullable NudgeNotice activeNudgeNotice() {
        NudgeNotice current = nudgeNotice;
        if (current == null) {
            return null;
        }
        if (System.currentTimeMillis() >= current.expiresAtMs()) {
            nudgeNotice = null;
            return null;
        }
        return current;
    }

    private void showNudgeLearnt(String detailKey, Object... args) {
        long durationMs = Math.round(Math.clamp(LaneAssistConfig.get().nudgeHudSeconds, 1.0D, 15.0D) * 1000.0D);
        nudgeNotice = new NudgeNotice(true, detailKey, args,
                System.currentTimeMillis() + durationMs);
    }

    private void showNudgeFollowed(String detailKey, Object... args) {
        long durationMs = Math.round(Math.clamp(LaneAssistConfig.get().nudgeHudSeconds, 1.0D, 15.0D) * 1000.0D);
        nudgeNotice = new NudgeNotice(false, detailKey, args,
                System.currentTimeMillis() + durationMs);
    }

    /**
     * Trigger a one-shot "Nudge Followed" HUD notice when riding across a
     * learned bridge polyline while lane assist is engaged.
     */
    private void checkBridgeNudgeFollowed(AbstractHorse horse, Level level) {
        if (!engaged || phase == Phase.MANUAL) {
            return;
        }
        if (level.getGameTime() % 10L != 0L) {
            return;
        }
        String dimension = dimensionId(level);
        String matchedKey = null;
        LaneAssistConfig.Nudge matched = null;
        double hx = horse.getX();
        double hy = horse.getY();
        double hz = horse.getZ();
        for (LaneAssistConfig.Nudge nudge : LaneAssistConfig.nudges()) {
            if (nudge == null || !nudge.enabled || !LaneAssistConfig.NUDGE_BRIDGE.equals(nudge.kind)
                    || !dimension.equals(nudge.dimension)) {
                continue;
            }
            for (int[] cell : LaneAssistConfig.parsePoints(nudge.points)) {
                if (Math.abs(cell[1] - hy) <= 2.5D
                        && horizontalDistance(hx, hz, cell[0] + 0.5D, cell[2] + 0.5D) <= 2.5D) {
                    matchedKey = dimension + ":" + nudge.x + "," + nudge.z + "->" + nudge.x2 + "," + nudge.z2;
                    matched = nudge;
                    break;
                }
            }
            if (matched != null) {
                break;
            }
        }
        if (matched == null) {
            activeBridgeNudgeKey = null;
            return;
        }
        if (!matchedKey.equals(activeBridgeNudgeKey)) {
            activeBridgeNudgeKey = matchedKey;
            int[] ends = LaneAssistConfig.bridgeEnds(matched.points);
            String from = ends == null ? (matched.x + ", " + matched.z) : (ends[0] + ", " + ends[1]);
            String to = ends == null ? (matched.x2 + ", " + matched.z2) : (ends[2] + ", " + ends[3]);
            showNudgeFollowed("hud.lane-assist-for-icys-better-horses.nudge_bridge_detail", from, to);
            log("NUDGE follow bridge {} -> {}", from, to);
        }
    }

    /**
     * Whether a freecam-style mod has detached the camera and is using the
     * movement keys itself. Raw W/A/S/D presses then belong to the camera, not
     * to the rider, so they must not count as manual input. Freecam's "Control
     * Player" mode hands the keys back to the rider and is not treated as
     * freecam camera control.
     */
    public static boolean isFreecamCameraActive(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return false;
        }
        Entity camera = mc.getCameraEntity();
        boolean detached = camera != null && camera != mc.player;
        return FreecamPolicy.cameraControlsInput(detached, FreecamCompat.isPlayerControlEnabled());
    }

    /**
     * Called from {@code LocalPlayerInputMixin} right after the local player's
     * input tick. While a freecam owns the movement keys, Better Horses' own
     * {@code KeyboardInput} mixin no longer runs (freecam swaps in a dummy
     * input), so the ridden horse stands still. Lane assist supplies the
     * forward key press and move vector itself while it is steering or rolling
     * through a junction in manual mode, and clears the input again when it is
     * not driving (or after dismounting).
     */
    public void applyFreecamDrive(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || player == null || player != mc.player) {
            return;
        }
        if (!(player.input instanceof ClientInputAccess input)) {
            freecamInputDriven = false;
            vanillaInputDriven = false;
            return;
        }
        Entity vehicle = player.getControlledVehicle();
        boolean isHorse = vehicle instanceof AbstractHorse horse
                && horse.getControllingPassenger() == player;
        boolean freecamActive = isFreecamCameraActive(mc);

        if (freecamActive) {
            vanillaInputDriven = false;
            boolean canDrive = isHorse && (vanillaMode || BhHorseKind.managed(vehicle));
            int gearForDrive = vanillaMode ? WALK_GEAR : selectedGear((AbstractHorse) vehicle);
            boolean drive = canDrive && FreecamPolicy.shouldDriveHorse(true, armed, isSteering(),
                    phase == Phase.MANUAL, gearForDrive);
            if (drive || freecamInputDriven) {
                input.laneAssist$setForward(drive);
            }
            if (drive && !vanillaMode) {
                ensureServerGearCap((AbstractHorse) vehicle, LaneAssistConfig.get(), true);
            }
            if (drive != freecamInputDriven) {
                log("FREECAM drive={} vanilla={} phase={}", drive, vanillaMode, phase);
            }
            freecamInputDriven = drive;
            return;
        }

        // Left freecam: drop the freecam flag.
        freecamInputDriven = false;

        // Vanilla mode (vanilla server or unmanaged horse): synthesize forward
        // auto-walk while lane assist is armed and steering, unless the rider
        // is holding a movement key.
        boolean rawKeyDown = mc.gui.screen() == null && (mc.options.keyUp.isDown()
                || mc.options.keyDown.isDown() || mc.options.keyLeft.isDown()
                || mc.options.keyRight.isDown());
        boolean driveVanilla = isHorse && vanillaMode && armed && !rawKeyDown
                && (isSteering() || phase == Phase.MANUAL);
        if (driveVanilla || vanillaInputDriven) {
            input.laneAssist$setForward(driveVanilla);
        }
        vanillaInputDriven = driveVanilla;
    }

    /** Most recent junction scan, for the saved-junctions screen. */
    public @Nullable IntersectionScanner.Scan lastSeenScan() {
        return lastSeenScan;
    }

    /**
     * The rider's selected gait gear for the player's horse, or 0 at halt.
     *
     * <p>Primary source is Better Horses' client-authoritative
     * {@code HorseGearController.selectedGear} (checked against
     * {@code gearedHorseId}). Unlike {@code bh_getGaitGear()}, it lives purely
     * on the client and can never be overwritten by an in-flight server
     * {@code SynchedEntityData} packet after {@code ensureServerGearCap} sent
     * the previous gear right before the rider shifted down to halt. At halt
     * (or reverse) it returns 0, keeping halt completely uncapped. Falls back
     * to {@code bh_getGaitGear()} if Better Horses' private field layout ever
     * changes.</p>
     */
    public int selectedGear(AbstractHorse horse) {
        if (initGearControllerReflection()) {
            try {
                int gearedId = gearHorseIdField.getInt(HorseGearController.INSTANCE);
                if (gearedId != horse.getId()) {
                    return 0;
                }
                int selected = gearSelectedField.getInt(HorseGearController.INSTANCE);
                if (selected < 0) {
                    return 0;
                }
                return Math.min(selected, BhGears.TOP_GEAR);
            } catch (IllegalAccessException | RuntimeException e) {
                LaneAssistForIcys.LOGGER.warn("[lane] could not read HorseGearController.selectedGear", e);
            }
        }
        try {
            int gait = IHorseData.of(horse).bh_getGaitGear();
            if (gait < 0) {
                return 0;
            }
            return Math.min(gait, BhGears.TOP_GEAR);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private static java.lang.reflect.Method gearApplyMethod;
    private static java.lang.reflect.Field gearSelectedField;
    private static java.lang.reflect.Field gearAppliedField;
    private static java.lang.reflect.Field gearHorseIdField;
    private static boolean gearReflectionAttempted;
    private static boolean gearReflectionReady;
    private int serverCapLoggedHorse = Integer.MIN_VALUE;
    private int serverCapLoggedGear = -1;

    private static boolean initGearControllerReflection() {
        if (gearReflectionAttempted) {
            return gearReflectionReady;
        }
        gearReflectionAttempted = true;
        try {
            gearSelectedField = HorseGearController.class.getDeclaredField("selectedGear");
            gearSelectedField.setAccessible(true);
            gearAppliedField = HorseGearController.class.getDeclaredField("appliedGear");
            gearAppliedField.setAccessible(true);
            gearHorseIdField = HorseGearController.class.getDeclaredField("gearedHorseId");
            gearHorseIdField.setAccessible(true);
            gearApplyMethod = HorseGearController.class.getDeclaredMethod(
                    "apply", AbstractHorse.class, int.class);
            gearApplyMethod.setAccessible(true);
            gearReflectionReady = true;
        } catch (ReflectiveOperationException e) {
            LaneAssistForIcys.LOGGER.warn("[lane] could not access HorseGearController internals", e);
            gearReflectionReady = false;
        }
        return gearReflectionReady;
    }

    /**
     * Suppresses Better Horses' automatic gear application without re-entering
     * {@code HorseGearController.tick} with a fake {@code forward=true} (which
     * clears reverse gear {@code -1} to {@code 0}). Returns {@code false} if
     * Better Horses' internals cannot be accessed so the caller can fall back.
     */
    public boolean applyAutoWalkPassThrough(AbstractHorse horse) {
        if (!initGearControllerReflection()) {
            return false;
        }
        try {
            HorseGearController controller = HorseGearController.INSTANCE;
            if (horse.getId() != gearHorseIdField.getInt(controller)) {
                gearHorseIdField.setInt(controller, horse.getId());
                gearSelectedField.setInt(controller, 0);
                gearAppliedField.setInt(controller, 0);
            }
            IHorseData data = IHorseData.of(horse);
            int gait = Math.max(gearSelectedField.getInt(controller), 0);
            if (gearAppliedField.getInt(controller) != 0
                    || data.bh_getGear() != 0
                    || data.bh_getGaitGear() != gait) {
                gearApplyMethod.invoke(controller, horse, 0);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LaneAssistForIcys.LOGGER.warn("[lane] could not apply auto-walk pass-through", e);
            return false;
        }
    }

    /**
     * Remove the transient manual speed cap modifier immediately when idle or
     * halted so no stale attribute value lingers across ticks.
     */
    private static void clearManualCapModifierIfInactive(AbstractHorse horse, int capGear, boolean keyDown) {
        if (keyDown && capGear > 0) {
            return;
        }
        var speedAttr = horse.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (speedAttr != null) {
            speedAttr.removeModifier(MANUAL_SPEED_CAP_ID);
        }
    }

    /**
     * Multiplayer speed-cap fix: on a server, Better Horses simulates your
     * horse from the gear payloads the client sends. Holding W/S makes BH
     * send applied gear 0 (pass-through = full vanilla speed on the server),
     * so no purely client-side cap can hold. While a movement key is held
     * and the cap is on, re-apply the selected gear through BH's own private
     * {@code apply} (sets applied+gait gears and sends the payload), so the
     * server's applied gear stays at your selection and its own speed handler
     * caps the horse there. BH's input tick will re-apply 0 next tick; ours
     * runs at end-tick, after it, so the server's final state each tick is
     * the capped gear. In singleplayer this is a no-op in effect (already
     * capped locally). Manual junction mode caps to walk the same way.
     */
    private void ensureServerGearCap(AbstractHorse horse, LaneAssistConfig.Data cfg) {
        ensureServerGearCap(horse, cfg, false);
    }

    private void ensureServerGearCap(AbstractHorse horse, LaneAssistConfig.Data cfg, boolean freecamDriving) {
        int capGear = phase == Phase.MANUAL ? WALK_GEAR : selectedGear(horse);
        boolean keyDown = manualKeyDown(horse);
        boolean driving = keyDown || freecamDriving || freecamInputDriven;
        // Halt (selected gear 0) is deliberately uncapped: plain manual riding
        // at full speed. Only a selected gear engages the cap.
        if (!GaitPolicy.capApplies(cfg.capManualSpeedToGear, capGear) || !driving) {
            clearManualCapModifierIfInactive(horse, GaitPolicy.capApplies(cfg.capManualSpeedToGear, capGear) ? capGear : 0, keyDown);
            return;
        }
        IHorseData data = IHorseData.of(horse);
        if (data.bh_getGear() == capGear) {
            return;
        }
        if (!initGearControllerReflection()) {
            return;
        }
        try {
            gearApplyMethod.invoke(HorseGearController.INSTANCE, horse, capGear);
            if (horse.getId() != serverCapLoggedHorse || capGear != serverCapLoggedGear) {
                serverCapLoggedHorse = horse.getId();
                serverCapLoggedGear = capGear;
                LaneAssistForIcys.LOGGER.info("[lane] server gear cap applied: horse={} gear={}", horse.getId(), capGear);
            }
        } catch (ReflectiveOperationException e) {
            LaneAssistForIcys.LOGGER.warn("[lane] could not re-apply gear for server speed cap", e);
        }
    }

    /**
     * Whether {@code BhGearTickMixin} should feed Better Horses' gear tick a
     * fake "forward held" so it stays in pass-through instead of auto-walking.
     *
     * <p>Auto-walk-with-gear is read live from the config (the same field
     * the Y key toggles), so the key and the Mod Menu option can never drift
     * apart. When it is off and the rider is not holding a real forward or
     * backward key, Better Horses would otherwise auto-apply the selected
     * gear and force a forward impulse; suppressing that keeps the horse
     * standing still. A/D only also suppresses, so steering in place with
     * auto-walk off does not start a walk.</p>
     */
    public boolean suppressAutoWalk(boolean riding, AbstractHorse horse, boolean forward, boolean backward) {
        if (!GaitPolicy.suppressAutoWalk(LaneAssistConfig.get().autoWalkWithGear, riding, horse != null,
                forward, backward)) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && horse.getControllingPassenger() == mc.player;
    }

    /** True while any movement key is held (manual pass-through) for this rider's horse. */
    public boolean manualKeyDown(AbstractHorse horse) {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.gui.screen() == null && mc.player != null
                && horse.getControllingPassenger() == mc.player
                && manualInputDown(mc);
    }

    /**
     * Gear to cap manual riding to while in rolling manual junction mode
     * (walk), or -1 outside it. Used by the speed-cap mixin so W during
     * manual mode cannot read as a full-speed pass-through.
     */
    public int resumeGearForCap() {
        return phase == Phase.MANUAL ? WALK_GEAR : -1;
    }

    /** Last junction scan line, even when debug logging is off (for the settings screen). */
    public @Nullable String lastScanLine() {
        return lastScanLine;
    }

    public void tick(Minecraft mc) {
        boolean toggled = false;
        while (LaneAssistForIcysClient.LANE_KEY.consumeClick()) {
            toggled = true;
        }
        boolean rememberPressed = false;
        while (LaneAssistForIcysClient.MEMORY_KEY.consumeClick()) {
            rememberPressed = true;
        }
        boolean autoWalkPressed = false;
        while (LaneAssistForIcysClient.AUTOWALK_KEY.consumeClick()) {
            autoWalkPressed = true;
        }
        boolean openConfigPressed = false;
        while (LaneAssistForIcysClient.OPEN_CONFIG_KEY.consumeClick()) {
            openConfigPressed = true;
        }
        // Keys typed into an open screen (chat, inventory, ...) must not toggle
        // or remember anything. When both keys share one physical key the
        // toggle wins, so disarming never also tries to remember a junction.
        if (mc.gui.screen() != null) {
            toggled = false;
            rememberPressed = false;
            autoWalkPressed = false;
            openConfigPressed = false;
        } else if (LaneAssistForIcysClient.LANE_KEY.same(LaneAssistForIcysClient.MEMORY_KEY)) {
            rememberPressed = false;
        }

        if (openConfigPressed) {
            mc.gui.setScreen(new LaneAssistForIcysConfigScreen(null));
            return;
        }

        // Auto-walk key: flips the one live config field the Mod Menu option
        // edits, so the key, the config screen and the gear-tick mixin always
        // agree. Works mounted or on foot (once a world is loaded).
        if (autoWalkPressed && mc.player != null && mc.level != null) {
            LaneAssistConfig.Data live = LaneAssistConfig.get();
            live.autoWalkWithGear = !live.autoWalkWithGear;
            LaneAssistConfig.save();
            message(mc, live.autoWalkWithGear
                    ? "message.lane-assist-for-icys-better-horses.auto_walk_on"
                    : "message.lane-assist-for-icys-better-horses.auto_walk_off");
            log("AUTOWALK config={}", live.autoWalkWithGear);
        }

        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            handleOffHorseToggle(mc, toggled);
            reset();
            return;
        }
        Level level = mc.level;
        Entity vehicle = player.getControlledVehicle();
        if (!(vehicle instanceof AbstractHorse horse) || horse.getControllingPassenger() != player) {
            handleOffHorseToggle(mc, toggled);
            reset();
            return;
        }
        boolean bhServer = false;
        try {
            bhServer = ClientPlayNetworking.canSend(HorseGearPayload.TYPE);
        } catch (RuntimeException ignored) {
            bhServer = false;
        }
        boolean managedBh = bhServer && BhHorseKind.managed(horse);
        vanillaMode = !managedBh;
        if (horse.getId() != horseId) {
            reset();
            horseId = horse.getId();
            vanillaMode = !managedBh;
            lastMoveX = horse.getX();
            lastMoveZ = horse.getZ();
        }

        IHorseData data = managedBh ? IHorseData.of(horse) : null;
        LaneAssistConfig.Data cfg = LaneAssistConfig.get();
        activeCartKind = (managedBh && cfg.cartsEnabled) ? detectCartKind(data) : CartPolicy.CartKind.NONE;

        drawJunctionMarkers(mc, horse, cfg, level);
        drawBridgeMarkers(mc, horse, cfg, level);
        checkBridgeNudgeFollowed(horse, level);
        tickTraverseSample(horse);
        if (!vanillaMode) {
            ensureServerGearCap(horse, cfg);
        }

        if (toggled) {
            if (armed) {
                log("DISARM horse={} phase={} gait={} vanilla={}", horseId, phase, currentGait(data), vanillaMode);
                disengage(horse, data, "toggle", true);
                armed = false;
                message(mc, "message.lane-assist-for-icys-better-horses.disarmed");
            } else {
                armed = true;
                message(mc, "message.lane-assist-for-icys-better-horses.armed");
                log("ARM horse={} vanilla={}", horseId, vanillaMode);
            }
        }

        if (rememberPressed && mc.gui.screen() == null) {
            rememberJunction(mc, horse, cfg, level);
        }

        // Dangerous Mode off: gallop (top gear) is never allowed while lane
        // assist is armed (Better Horses mode only).
        if (!vanillaMode && data != null && GaitPolicy.mustDropFromTopGear(armed, cfg.dangerousMode,
                data.bh_getGaitGear(), BhGears.TOP_GEAR)) {
            int before = data.bh_getGaitGear();
            int guard = 0;
            while (data.bh_getGaitGear() > GaitPolicy.maxAllowedGear(cfg.dangerousMode, BhGears.TOP_GEAR)
                    && guard++ < 8) {
                HorseGearController.INSTANCE.shift(horse, -1);
            }
            log("MAX_SPEED blocked with Dangerous Mode off fromGear={} toGear={}", before,
                    data.bh_getGaitGear());
            message(mc, "message.lane-assist-for-icys-better-horses.max_speed_blocked");
        }

        if (phase == Phase.MANUAL) {
            tickManual(mc, horse, data, cfg, level);
            return;
        }

        if (riderControl) {
            tickTraverseLearning(horse, cfg, level);
        }

        // Pressing any movement key hands control back to the rider immediately.
        // Releasing the keys lets armed lane assist pick the path up again.
        // Chat and the player inventory are passive screens: lane following
        // simply continues while they are open (typed keys are ignored above).
        boolean passiveScreen = isPassiveScreen(mc);
        boolean manuallyRiding = mc.gui.screen() == null && manualInputDown(mc);
        boolean freeLook = data != null && data.bh_isFreeLook();
        if ((mc.gui.screen() != null && !passiveScreen) || freeLook || manuallyRiding) {
            if (manuallyRiding) {
                boolean wasActive = engaged || phase != Phase.NONE;
                boolean wasRiderControl = riderControl;
                boolean announce = wasActive && !wasRiderControl;
                if (phase == Phase.COMMITTED && activeScan != null) {
                    markResolved(activeScan.junction().at());
                    if (cfg.learnNudges) {
                        yieldEntryJunction = activeScan.junction().at();
                        yieldScan = activeScan;
                        yieldEntryYaw = horse.getYRot();
                        yieldEntryCaptured = true;
                    }
                } else if (phase == Phase.APPROACH && approachJunction != null) {
                    markResolved(approachJunction);
                    if (cfg.learnNudges && approachScan != null) {
                        yieldEntryJunction = approachJunction;
                        yieldScan = approachScan;
                        yieldEntryYaw = horse.getYRot();
                        yieldEntryCaptured = true;
                    }
                }
                disengage(horse, data, "manual input", true);
                if (wasActive || wasRiderControl) {
                    riderControl = true;
                }
                if (announce) {
                    message(mc, "message.lane-assist-for-icys-better-horses.manual_control");
                }
            } else {
                disengage(horse, data, "screen/free-look", true);
            }
            return;
        }

        if (!vanillaMode && data != null) {
            if (cornerShiftDown > 0 && expectedGait >= 0 && data.bh_getGaitGear() != expectedGait) {
                cornerShiftDown = 0;
                expectedGait = -1;
            }
            if ((phase == Phase.APPROACH || phase == Phase.COMMITTED)
                    && approachGear >= 0 && data.bh_getGaitGear() != approachGear) {
                if (phase == Phase.COMMITTED && activeScan != null) {
                    markResolved(activeScan.junction().at());
                } else if (phase == Phase.APPROACH && approachJunction != null) {
                    markResolved(approachJunction);
                }
                log("{} end reason=rider gear change gait={}", phase, data.bh_getGaitGear());
                disengage(horse, data, "rider gear change", false);
                return;
            }
        }

        BlockPos path = PathProbe.pathUnder(horse);
        if (path != null) {
            graceTicks = cfg.pathGraceTicks;
        } else if (graceTicks > 0) {
            graceTicks--;
        }
        boolean cruise = vanillaMode || currentGait(data) > 0;
        boolean ready = armed && (vanillaMode || !cfg.requireCruise || cruise) && graceTicks > 0;
        if (!ready) {
            boolean wasEngaged = engaged;
            disengage(horse, data, path == null ? "path lost" : "not cruising", true);
            if (wasEngaged) {
                message(mc, "message.lane-assist-for-icys-better-horses.lost");
            }
            return;
        }

        BlockPos start = path != null ? path : PathProbe.nearestPath(horse, 3);
        if (start == null) {
            disengage(horse, data, "no lane nearby", true);
            return;
        }
        LanePath.PathView view = view(level);
        int effectiveScanLength = Math.max(cfg.scanLengthBlocks,
                cfg.smartGallop ? cfg.gallopOpenBlocks + 2 : cfg.scanLengthBlocks);
        LanePath.TraceOptions traceOpts = new LanePath.TraceOptions(effectiveScanLength, cfg.gapBridgeBlocks,
                cfg.rampBudgetBlocks, cfg.maxStepUp, cfg.maxStepDown);
        List<LanePath.GridPos> chain = LanePath.trace(view, grid(start), horse.getYRot(), traceOpts).chain();
        if (chain.size() < 2) {
            disengage(horse, data, "no chain", true);
            return;
        }

        int approachDist = cfg.intersectionApproachBlocks + CartPolicy.extraApproachBlocks(activeCartKind);
        double clearDist = cfg.intersectionClearBlocks + CartPolicy.extraClearBlocks(activeCartKind);
        if (phase == Phase.NONE && cfg.intersectionsEnabled) {
            double resolveRadius = clearDist + 3.0D;
            if (hasResolved && horizontalDistance(horse.getX(), horse.getZ(), resolvedX, resolvedZ) >= resolveRadius) {
                hasResolved = false;
            }
            if (level.getGameTime() % 4L == 0L) {
                IntersectionScanner.Options options = scannerOptions(cfg);
                int gallopLook = Math.max(approachDist, cfg.smartGallop ? approachDist + 6 : approachDist);
                IntersectionScanner.Scan scan = IntersectionScanner.scan(view, chain, horse.getYRot(),
                        gallopLook, options);
                lastJunctionAhead = false;
                if (scan != null) {
                    lastSeenScan = scan;
                    double jDist = horizontalDistance(horse.getX(), horse.getZ(),
                            scan.junction().at().centerX(), scan.junction().at().centerZ());
                    boolean oldJunction = hasResolved
                            && horizontalDistance(scan.junction().at().centerX(), scan.junction().at().centerZ(),
                            resolvedX, resolvedZ) < resolveRadius;
                    if (!oldJunction) {
                        lastJunctionAhead = true;
                        if (jDist <= approachDist) {
                            lastApplyUsedNudge = false;
                            scan = applyJunctionMemory(level, scan, chain, horse.getYRot());
                            logScan(scan, horse);
                            if (scan.ambiguous()) {
                                startApproach(horse, data, scan);
                            } else {
                                beginCommit(horse, data, scan, cfg, lastApplyUsedNudge);
                            }
                        }
                    }
                }
            }
        }

        int gait = vanillaMode ? 2 : currentGait(data);
        int lookahead = Math.max(2, cfg.lookaheadBlocks + Math.max(0, gait - 2));
        float bendAhead = cfg.betterCornering
                ? LanePath.maxBendAhead(chain, horse.getYRot(), Math.max(lookahead + 4, 8))
                : 0.0F;
        double dropAhead = cfg.betterCornering
                ? LanePath.maxDropAhead(view, chain, 5)
                : 0.0D;

        // Better cornering: check walls/fences around the turn midpoint & target.
        // If an obstacle sits on the inside of a bend, shorten lookahead by 1
        // (L-shape guard) and bias steering outward away from the block.
        int effectiveLookahead = lookahead;
        boolean narrowTurn = false;
        double avoidLateralBias = 0.0D;
        if (cfg.betterCornering && phase != Phase.COMMITTED && chain.size() >= 3) {
            int probeIdx = Math.min(chain.size() - 1, Math.max(1, lookahead / 2));
            LanePath.GridPos probe = chain.get(probeIdx);
            boolean leftBlocked = isSideBlocked(level, probe, horse.getYRot(), -1, activeCartKind);
            boolean rightBlocked = isSideBlocked(level, probe, horse.getYRot(), 1, activeCartKind);
            if (leftBlocked && rightBlocked) {
                narrowTurn = true;
                if (bendAhead >= cfg.cornerGearDownAngle) {
                    effectiveLookahead = Math.max(2, lookahead - 1);
                }
            } else if (leftBlocked || rightBlocked) {
                // Push away from the blocked side; also hug sharp L-turns.
                avoidLateralBias = leftBlocked ? 0.55D : -0.55D;
                if (bendAhead >= cfg.cornerGearDownAngle) {
                    effectiveLookahead = Math.max(2, lookahead - 1);
                }
            }
        }

        LanePath.Point target = phase == Phase.COMMITTED
                ? committedTarget(view, chain, horse, activeScan, effectiveLookahead, cfg)
                : LanePath.corridorCenter(view, chain, effectiveLookahead);
        if (avoidLateralBias != 0.0D) {
            double rad = Math.toRadians(horse.getYRot());
            // Right-hand perpendicular vector for Minecraft yaw (0 = +Z, 90 = -X).
            double rightX = -Math.cos(rad);
            double rightZ = -Math.sin(rad);
            target = new LanePath.Point(target.x() + rightX * avoidLateralBias,
                    target.z() + rightZ * avoidLateralBias);
        }
        double targetDx = target.x() - horse.getX();
        double targetDz = target.z() - horse.getZ();
        float desired = targetDx * targetDx + targetDz * targetDz < 0.25D
                ? horse.getYRot()
                : LaneFollower.desiredYaw(horse.getX(), horse.getZ(), target.x(), target.z());
        float turnScale = CartPolicy.turnScale(activeCartKind,
                cfg.cartTurnScaleBuggy, cfg.cartTurnScaleWagon, cfg.cartTurnScaleCoach);
        float maxStep = LaneFollower.maxTurnPerTick(gait) * turnScale;
        boolean wasEngaged = engaged;
        steerYaw = LaneFollower.approachYaw(horse.getYRot(), desired, maxStep);
        hasSteerYaw = true;
        engaged = true;
        if (!wasEngaged) {
            riderControl = false;
            if (suppressLockedMessage) {
                suppressLockedMessage = false;
            } else {
                message(mc, "message.lane-assist-for-icys-better-horses.locked");
            }
            if (yieldEntryCaptured && cfg.learnNudges) {
                learnJunctionFromYield(mc, horse, level, start);
            }
            clearYieldEntry();
            clearTraverse();
            log("ENGAGE horse={} gait={} vanilla={} cart={} path={} chain={}",
                    horseId, gait, vanillaMode, activeCartKind, start.toShortString(), chain.size());
            lastMoveX = horse.getX();
            lastMoveZ = horse.getZ();
            stillTicks = 0;
        }

        float error = Math.abs(LaneFollower.wrapDegrees(desired - horse.getYRot()));
        float cornerError = Math.max(error, bendAhead);
        boolean openStraight = LanePath.isOpenStraight(chain, horse.getYRot(),
                cfg.gallopOpenBlocks, cfg.gallopMaxBendAngle);

        if (phase == Phase.APPROACH) {
            tickApproach(mc, horse, data, cfg, level, view, chain, approachDist);
            if (phase == Phase.MANUAL) {
                return;
            }
        }
        if (phase == Phase.COMMITTED) {
            walkTicks++;
            IntersectionScanner.Junction junction = activeScan.junction();
            double fromJunction = horizontalDistance(horse.getX(), horse.getZ(),
                    junction.at().centerX(), junction.at().centerZ());
            if (fromJunction >= clearDist && walkTicks >= 10) {
                log("COMMIT clear at={} ticks={} fromJunction={}", shortPos(junction.at()), walkTicks, fmt(fromJunction));
                markResolved(junction.at());
                if (!vanillaMode && data != null) {
                    shiftTo(horse, data, Math.min(resumeGear, maxAllowedGearNow(cfg)));
                    log("COMMIT resume gear={}", data.bh_getGaitGear());
                }
                phase = Phase.NONE;
                activeScan = null;
                approachGear = -1;
                resumeGear = -1;
                walkTicks = 0;
                gait = vanillaMode ? 2 : currentGait(data);
            }
        } else if (phase == Phase.NONE && !vanillaMode && data != null) {
            updateSmartGallopAndCartCap(mc, horse, data, cfg, openStraight, lastJunctionAhead);
            updateCornerGears(mc, horse, data, cfg, cornerError, narrowTurn, dropAhead);
        }

        double movedX = horse.getX() - lastMoveX;
        double movedZ = horse.getZ() - lastMoveZ;
        if (movedX * movedX + movedZ * movedZ > 0.25D) {
            lastMoveX = horse.getX();
            lastMoveZ = horse.getZ();
            stillTicks = 0;
        } else if (++stillTicks > cfg.stuckReleaseTicks) {
            log("RELEASE stuck horse={} at={}", horseId, horse.blockPosition().toShortString());
            message(mc, "message.lane-assist-for-icys-better-horses.stuck");
            disengage(horse, data, "stuck", true);
            return;
        }

        if (cfg.debugLog && level.getGameTime() % 20L == 0L) {
            LanePath.GridPos aim = chain.get(Math.min(lookahead, chain.size() - 1));
            log("RUN phase={} gait={} path={} chain={} aim={} target=({}, {}) yaw={} desired={} err={} resolved={}",
                    phase, gait, start.toShortString(), chain.size(), shortPos(aim),
                    fmt(target.x()), fmt(target.z()), fmt(horse.getYRot()), fmt(desired), fmt(error), hasResolved);
            if (phase == Phase.COMMITTED && activeScan != null) {
                log("  COMMIT at={} chosenYaw={} length={} reason={}", shortPos(activeScan.junction().at()),
                        fmt(activeScan.chosen().yaw()), activeScan.chosen().length(), activeScan.reason());
            }
        }
        if (cfg.debugParticles) {
            debugParticles(mc, chain, target, horse.getY());
        }
    }

    private void enterManual(Minecraft mc, AbstractHorse horse, @Nullable IHorseData data, IntersectionScanner.Scan scan) {
        if (!vanillaMode && data != null) {
            if (cornerShiftDown > 0) {
                restoreCornerGears(horse);
            }
            if (phase == Phase.NONE || resumeGear < 0) {
                resumeGear = data.bh_getGaitGear();
            }
            if (data.bh_getGaitGear() != WALK_GEAR) {
                shiftTo(horse, data, WALK_GEAR);
            }
        }
        phase = Phase.MANUAL;
        manualJunction = scan.junction();
        if (LaneAssistConfig.get().learnNudges) {
            manualEntryJunction = scan.junction().at();
            manualScan = scan;
            manualEntryYaw = horse.getYRot();
            manualEntryCaptured = true;
        }
        activeScan = null;
        approachScan = null;
        approachJunction = null;
        approachGear = -1;
        engaged = false;
        hasSteerYaw = false;
        cornerShiftDown = 0;
        cornerTicks = 0;
        straightTicks = 0;
        stillTicks = 0;
        expectedGait = -1;
        message(mc, "message.lane-assist-for-icys-better-horses.manual_mode");
        log("MANUAL begin at={} fromGear={} manualGear={} horse=({}, {}) dist={} reason={} arms={}",
                shortPos(scan.junction().at()), resumeGear, currentGait(data),
                fmt(horse.getX()), fmt(horse.getZ()),
                fmt(horizontalDistance(horse.getX(), horse.getZ(),
                        scan.junction().at().centerX(), scan.junction().at().centerZ())),
                scan.reason(), armSummary(scan.arms()));
    }

    /**
     * A junction is real but the longest road is not clear yet. Remember the
     * rider's gear, drop to walk and keep following the lane toward the
     * junction while rescanning; once it is close, steering is handed to the
     * rider at walk.
     */
    private void startApproach(AbstractHorse horse, @Nullable IHorseData data, IntersectionScanner.Scan scan) {
        if (!vanillaMode && data != null) {
            if (cornerShiftDown > 0) {
                restoreCornerGears(horse);
            }
            resumeGear = data.bh_getGaitGear();
            approachGear = WALK_GEAR;
            shiftTo(horse, data, approachGear);
        }
        phase = Phase.APPROACH;
        approachScan = scan;
        approachJunction = scan.junction().at();
        walkTicks = 0;
        log("APPROACH junction at={} fromGear={} slowGear={} horse=({}, {}) dist={} reason={} arms={}",
                shortPos(scan.junction().at()), resumeGear, currentGait(data),
                fmt(horse.getX()), fmt(horse.getZ()),
                fmt(horizontalDistance(horse.getX(), horse.getZ(),
                        scan.junction().at().centerX(), scan.junction().at().centerZ())),
                scan.reason(), armSummary(scan.arms()));
    }

    private void beginCommit(AbstractHorse horse, @Nullable IHorseData data, IntersectionScanner.Scan scan,
                             LaneAssistConfig.Data cfg, boolean usedNudge) {
        if (!vanillaMode && data != null) {
            if (cornerShiftDown > 0) {
                restoreCornerGears(horse);
            }
            resumeGear = data.bh_getGaitGear();
            approachGear = GaitPolicy.commitGear(usedNudge, resumeGear, cfg.nudgeFollowedGear,
                    WALK_GEAR, maxAllowedGearNow(cfg));
            shiftTo(horse, data, approachGear);
        }
        phase = Phase.COMMITTED;
        activeScan = scan;
        approachScan = null;
        approachJunction = null;
        walkTicks = 0;
        log("COMMIT junction at={} chainIndex={} fromGear={} commitGear={} nudge={} chosenYaw={} length={} reason={} arms={}",
                shortPos(scan.junction().at()), scan.junction().chainIndex(), resumeGear,
                currentGait(data), usedNudge, fmt(scan.chosen().yaw()), scan.chosen().length(),
                scan.reason(), armSummary(scan.arms()));
    }

    private void tickApproach(Minecraft mc, AbstractHorse horse, @Nullable IHorseData data,
                              LaneAssistConfig.Data cfg, Level level, LanePath.PathView view,
                              List<LanePath.GridPos> chain, int approachDist) {
        if (approachJunction == null) {
            phase = Phase.NONE;
            return;
        }
        if (level.getGameTime() % 12L == 0L) {
            IntersectionScanner.Scan scan = IntersectionScanner.scan(view, chain, horse.getYRot(),
                    approachDist, scannerOptions(cfg));
            if (scan != null) {
                lastSeenScan = scan;
                double moved = horizontalDistance(scan.junction().at().centerX(),
                        scan.junction().at().centerZ(), approachJunction.centerX(), approachJunction.centerZ());
                if (moved <= 3.5D) {
                    lastApplyUsedNudge = false;
                    scan = applyJunctionMemory(level, scan, chain, horse.getYRot());
                    if (!scan.ambiguous()) {
                        logScan(scan, horse);
                        log("APPROACH resolved while walking");
                        beginCommit(horse, data, scan, cfg, lastApplyUsedNudge);
                        return;
                    }
                    approachScan = scan;
                    approachJunction = scan.junction().at();
                }
            }
        }
        double distance = horizontalDistance(horse.getX(), horse.getZ(),
                approachJunction.centerX(), approachJunction.centerZ());
        if (distance <= STOP_DISTANCE && approachScan != null) {
            enterManual(mc, horse, data, approachScan);
        }
    }

    /**
     * Rolling manual mode: the horse keeps walking at gear 1 with steering left
     * to the rider. No prompt loop and no halting - as soon as the rider is
     * clear of the junction and heading down a lane, lane assist snaps back on
     * and restores the remembered gear.
     */
    private void tickManual(Minecraft mc, AbstractHorse horse, @Nullable IHorseData data,
                            LaneAssistConfig.Data cfg, Level level) {
        if (manualJunction == null) {
            phase = Phase.NONE;
            return;
        }
        if (mc.gui.screen() != null && !isPassiveScreen(mc)) {
            return;
        }
        if (!vanillaMode && data != null) {
            if (manualInputDown(mc) && data.bh_getGaitGear() <= 0) {
                shiftTo(horse, data, WALK_GEAR);
            }
            int gait = data.bh_getGaitGear();
            if (gait > WALK_GEAR) {
                log("MANUAL end reason=rider gear gait={}", gait);
                markResolved(manualJunction.at());
                disengage(horse, data, "rider gear in manual", false);
                return;
            }
        }

        LanePath.GridPos at = manualJunction.at();
        double junctionX = at.centerX();
        double junctionZ = at.centerZ();
        double distance = horizontalDistance(horse.getX(), horse.getZ(), junctionX, junctionZ);
        double towardJunction = ManualPathPolicy.forwardDot(horse.getYRot(), horse.getX(), horse.getZ(),
                junctionX, junctionZ);
        double clearDist = cfg.intersectionClearBlocks + CartPolicy.extraClearBlocks(activeCartKind);

        boolean detected = false;
        int chainCells = 0;
        if (distance >= clearDist) {
            BlockPos start = PathProbe.pathUnder(horse);
            if (start != null) {
                LanePath.PathView view = view(level);
                chainCells = LanePath.trace(view, grid(start), horse.getYRot(), traceOptions(cfg)).chain().size();
                detected = ManualPathPolicy.usable(chainCells, cfg.manualPathMinBlocks, distance,
                        towardJunction, clearDist);
            }
        }

        if (detected) {
            int gear = Math.max(0, resumeGear);
            log("MANUAL resume at={} junction={} dist={} chain={} gear={}",
                    shortPos(horse.blockPosition()), shortPos(at), fmt(distance), chainCells, gear);
            if (cfg.learnNudges && manualEntryCaptured) {
                learnJunctionFromManual(mc, horse, level, manualEntryJunction, manualScan, manualEntryYaw);
                clearManualEntry();
            }
            message(mc, "message.lane-assist-for-icys-better-horses.path_detected");
            markResolved(at);
            if (!vanillaMode && data != null) {
                shiftTo(horse, data, Math.min(gear, maxAllowedGearNow(cfg)));
            }
            phase = Phase.NONE;
            manualJunction = null;
            resumeGear = -1;
            suppressLockedMessage = true;
            engaged = false;
            hasSteerYaw = false;
        }
    }

    private LanePath.Point committedTarget(LanePath.PathView view, List<LanePath.GridPos> chain,
                                           AbstractHorse horse, IntersectionScanner.Scan scan,
                                           int lookahead, LaneAssistConfig.Data cfg) {
        List<LanePath.GridPos> route = scan.chosen().route();
        int nearest = -1;
        double best = 4.0D;
        for (int i = 0; i < route.size(); i++) {
            LanePath.GridPos pos = route.get(i);
            double d = horizontalDistance(horse.getX(), horse.getZ(), pos.centerX(), pos.centerZ());
            if (d < best) {
                best = d;
                nearest = i;
            }
        }
        double toJunction = horizontalDistance(horse.getX(), horse.getZ(),
                scan.junction().at().centerX(), scan.junction().at().centerZ());
        if (nearest < 0 && toJunction > cfg.lookaheadBlocks + 1.5D) {
            return LanePath.corridorCenter(view, chain, lookahead);
        }
        int step = Math.max(2, Math.min(3, lookahead - 1));
        int index = Math.min(route.size() - 1, Math.max(0, nearest) + step);
        return LanePath.corridorCenter(view, route, index);
    }

    /**
     * Check whether a solid/collidable block sits beside a path cell at horse
     * torso height (side = -1 left, +1 right relative to {@code yawDeg}).
     * Checks 1 block further out when pulling a wide wagon or coach.
     */
    private static boolean isSideBlocked(Level level, LanePath.GridPos cell, float yawDeg,
                                         int side, CartPolicy.CartKind cart) {
        double rad = Math.toRadians(yawDeg);
        double rightX = -Math.cos(rad);
        double rightZ = -Math.sin(rad);
        double maxDist = (cart == CartPolicy.CartKind.WAGON || cart == CartPolicy.CartKind.COACH) ? 2.0D : 1.25D;
        for (double dist = 1.0D; dist <= maxDist; dist += 1.0D) {
            int bx = (int) Math.floor(cell.centerX() + rightX * side * dist);
            int bz = (int) Math.floor(cell.centerZ() + rightZ * side * dist);
            BlockPos torso = new BlockPos(bx, cell.y() + 1, bz);
            if (level.hasChunkAt(torso) && !level.getBlockState(torso).getCollisionShape(level, torso).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void updateCornerGears(Minecraft mc, AbstractHorse horse, IHorseData data,
                                   LaneAssistConfig.Data cfg, float error,
                                   boolean narrowTurn, double dropAhead) {
        if (shiftCooldown > 0) {
            shiftCooldown--;
        }
        if (!cfg.cornerGearDown || data.bh_getGaitGear() <= 0) {
            return;
        }
        int current = data.bh_getGaitGear();
        int targetFloor = cfg.betterCornering
                ? GaitPolicy.cornerMaxGear(current, error, cfg.cornerGearDownAngle,
                        60.0D, narrowTurn, dropAhead, WALK_GEAR, 2)
                : (error > cfg.cornerGearDownAngle ? WALK_GEAR : current);

        if (targetFloor < current) {
            cornerTicks++;
            straightTicks = 0;
            if (cornerTicks >= 5 && shiftCooldown == 0 && cornerShiftDown < 2) {
                HorseGearController.INSTANCE.shift(horse, -1);
                cornerShiftDown++;
                shiftCooldown = cfg.cornerShiftCooldownTicks;
                expectedGait = data.bh_getGaitGear();
                log("CORNER gear down gait={} error={} narrow={} drop={}",
                        expectedGait, fmt(error), narrowTurn, fmt(dropAhead));
                gaitMessage(mc, expectedGait);
            }
        } else if (error < cfg.cornerStraightenAngle && !narrowTurn && dropAhead < 1.0D) {
            straightTicks++;
            cornerTicks = 0;
            if (straightTicks >= cfg.cornerRestoreTicks && shiftCooldown == 0 && cornerShiftDown > 0) {
                HorseGearController.INSTANCE.shift(horse, 1);
                cornerShiftDown--;
                shiftCooldown = cfg.cornerShiftCooldownTicks;
                expectedGait = data.bh_getGaitGear();
                log("CORNER gear restore gait={}", expectedGait);
                gaitMessage(mc, expectedGait);
                straightTicks = 0;
            }
        }
    }

    private void restoreCornerGears(AbstractHorse horse) {
        int shifts = cornerShiftDown;
        cornerShiftDown = 0;
        expectedGait = -1;
        for (int i = 0; i < shifts; i++) {
            HorseGearController.INSTANCE.shift(horse, 1);
        }
    }

    /** Shift through Better Horses' own gear controller until the gait reaches {@code target}. */
    private void shiftTo(AbstractHorse horse, IHorseData data, int target) {
        int guard = 0;
        while (data.bh_getGaitGear() > target && guard++ < 12) {
            HorseGearController.INSTANCE.shift(horse, -1);
        }
        while (data.bh_getGaitGear() < target && guard++ < 24) {
            HorseGearController.INSTANCE.shift(horse, 1);
        }
    }

    private static int currentGait(@Nullable IHorseData data) {
        return data == null ? 0 : data.bh_getGaitGear();
    }

    private CartPolicy.CartKind detectCartKind(@Nullable IHorseData data) {
        if (data == null) {
            return CartPolicy.CartKind.NONE;
        }
        try {
            boolean hasCart = data.bh_hasCartGear();
            if (!hasCart) {
                return CartPolicy.CartKind.NONE;
            }
            Object type = data.bh_getCartType();
            String typeName = type instanceof Enum<?> e ? e.name() : null;
            return CartPolicy.fromTypeName(true, typeName);
        } catch (RuntimeException | LinkageError ignored) {
            return CartPolicy.CartKind.NONE;
        }
    }

    private int maxAllowedGearNow(LaneAssistConfig.Data cfg) {
        int baseMax = GaitPolicy.maxAllowedGear(cfg.dangerousMode, BhGears.TOP_GEAR);
        if (!cfg.cartsEnabled || activeCartKind == CartPolicy.CartKind.NONE) {
            return baseMax;
        }
        int cartMax = CartPolicy.maxGear(activeCartKind, cfg.cartBuggyMaxGear,
                cfg.cartWagonMaxGear, cfg.cartCoachMaxGear, BhGears.TOP_GEAR);
        return Math.min(baseMax, cartMax);
    }

    private void updateSmartGallopAndCartCap(Minecraft mc, AbstractHorse horse, IHorseData data,
                                             LaneAssistConfig.Data cfg, boolean openStraight,
                                             boolean junctionAhead) {
        int gait = data.bh_getGaitGear();
        int maxGear = maxAllowedGearNow(cfg);
        if (gait > maxGear) {
            shiftTo(horse, data, maxGear);
            smartGallopHeldBack = false;
            log("CART cap gear={} cart={}", maxGear, activeCartKind);
            gaitMessage(mc, data.bh_getGaitGear());
            return;
        }
        boolean canGallop = cfg.dangerousMode && maxGear >= BhGears.TOP_GEAR;
        if (!canGallop || !cfg.smartGallop) {
            smartGallopHeldBack = false;
            return;
        }
        if (GaitPolicy.shouldHoldBackGallop(cfg.smartGallop, openStraight, junctionAhead)) {
            if (gait >= BhGears.TOP_GEAR) {
                shiftTo(horse, data, Math.max(WALK_GEAR, BhGears.TOP_GEAR - 1));
                smartGallopHeldBack = true;
                log("SMART_GALLOP held back (open={} junction={})", openStraight, junctionAhead);
                gaitMessage(mc, data.bh_getGaitGear());
            }
        } else if (smartGallopHeldBack && straightTicks >= cfg.cornerRestoreTicks && shiftCooldown == 0) {
            smartGallopHeldBack = false;
            shiftTo(horse, data, BhGears.TOP_GEAR);
            shiftCooldown = cfg.cornerShiftCooldownTicks;
            log("SMART_GALLOP restored on open straight");
            gaitMessage(mc, data.bh_getGaitGear());
        }
    }

    private void disengage(AbstractHorse horse, @Nullable IHorseData data, String reason, boolean restoreGear) {
        Phase before = phase;
        if (engaged || before != Phase.NONE) {
            log("RELEASE reason={} phase={} gait={}", reason, before, currentGait(data));
        }
        if (!vanillaMode && data != null) {
            if (before == Phase.COMMITTED || before == Phase.APPROACH || before == Phase.MANUAL) {
                if (restoreGear && resumeGear >= 0) {
                    shiftTo(horse, data, resumeGear);
                }
                activeScan = null;
                approachScan = null;
                approachJunction = null;
                approachGear = -1;
                walkTicks = 0;
            } else if (restoreGear && engaged && (cornerShiftDown > 0 || smartGallopHeldBack)) {
                restoreCornerGears(horse);
                if (smartGallopHeldBack && LaneAssistConfig.get().dangerousMode) {
                    shiftTo(horse, data, Math.min(BhGears.TOP_GEAR, maxAllowedGearNow(LaneAssistConfig.get())));
                }
            }
        } else {
            activeScan = null;
            approachScan = null;
            approachJunction = null;
            approachGear = -1;
            walkTicks = 0;
        }
        smartGallopHeldBack = false;
        phase = Phase.NONE;
        manualJunction = null;
        suppressLockedMessage = false;
        riderControl = false;
        engaged = false;
        hasSteerYaw = false;
        cornerShiftDown = 0;
        cornerTicks = 0;
        straightTicks = 0;
        stillTicks = 0;
        expectedGait = -1;
        resumeGear = -1;
        clearManualEntry();
        clearTraverse();
    }

    private void reset() {
        horseId = NO_HORSE;
        // Persistent toggle: stay armed across dismounts/horse changes (the
        // gear starts at halt on the next mount; engagement waits for a gear).
        if (!LaneAssistConfig.get().togglePersistent) {
            armed = false;
        }
        engaged = false;
        hasSteerYaw = false;
        graceTicks = 0;
        cornerShiftDown = 0;
        cornerTicks = 0;
        straightTicks = 0;
        shiftCooldown = 0;
        expectedGait = -1;
        phase = Phase.NONE;
        activeScan = null;
        approachScan = null;
        approachJunction = null;
        manualJunction = null;
        resumeGear = -1;
        approachGear = -1;
        walkTicks = 0;
        hasResolved = false;
        resolvedX = 0.0D;
        resolvedZ = 0.0D;
        suppressLockedMessage = false;
        riderControl = false;
        freecamInputDriven = false;
        vanillaInputDriven = false;
        vanillaMode = false;
        activeCartKind = CartPolicy.CartKind.NONE;
        smartGallopHeldBack = false;
        lastJunctionAhead = false;
        lastApplyUsedNudge = false;
        nudgeNotice = null;
        activeBridgeNudgeKey = null;
        lastSeenScan = null;
        clearManualEntry();
        clearYieldEntry();
        clearTraverse();
        stillTicks = 0;
    }

    private void markResolved(LanePath.GridPos pos) {
        hasResolved = true;
        resolvedX = pos.centerX();
        resolvedZ = pos.centerZ();
    }

    private void logScan(IntersectionScanner.Scan scan, AbstractHorse horse) {
        String line = String.format("[lane] SCAN junction=%s chainIndex=%d horse=(%s, %s) arms=%s outcome=%s reason=%s",
                shortPos(scan.junction().at()), scan.junction().chainIndex(),
                fmt(horse.getX()), fmt(horse.getZ()), armSummary(scan.arms()),
                scan.ambiguous() ? "MANUAL" : "PICK", scan.reason());
        lastScanLine = line;
        if (LaneAssistConfig.get().debugLog) {
            LaneAssistForIcys.LOGGER.info("{}", line);
        }
    }

    /**
     * Whether the rider is holding a movement key for the horse.
     *
     * <p>While a freecam controls the camera (and not in Freecam's "Control
     * Player" mode), W/A/S/D move the camera, not the horse, so they do not
     * count as manual input: lane assist keeps steering and does not yield.</p>
     */
    static boolean manualInputDown(Minecraft mc) {
        if (isFreecamCameraActive(mc)) {
            return false;
        }
        return mc.options.keyUp.isDown() || mc.options.keyDown.isDown()
                || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown();
    }

    /**
     * The key the rider pressed to pin the current/nearby junction decision.
     * Writes a junction nudge for the current entry: first press saves
     * "always go straight" from this entry; further presses cycle the
     * decision through the scanned arms' headings (and back to straight) in
     * that same nudge record. Learned nudges from actual driving live in the
     * same list - this key just pins/orders the same decision explicitly.
     */
    private void rememberJunction(Minecraft mc, AbstractHorse horse, LaneAssistConfig.Data cfg, Level level) {
        LanePath.GridPos target = resolveJunctionTarget(horse, cfg, level);
        if (target == null) {
            message(mc, "message.lane-assist-for-icys-better-horses.junction_none");
            log("REMEMBER no junction nearby horse=({}, {})", fmt(horse.getX()), fmt(horse.getZ()));
            return;
        }
        String dimension = dimensionId(level);
        float entryYaw = horse.getYRot();
        boolean existed = nudgesExistedBefore(dimension, target, entryYaw);
        LaneAssistConfig.Nudge nudge = LaneAssistConfig.findOrCreateJunctionNudge(
                dimension, target.x(), target.y(), target.z(), entryYaw);
        List<IntersectionScanner.Arm> arms = armsForTarget(horse, cfg, level, target);
        if (arms.isEmpty()) {
            LaneAssistConfig.learnJunctionNudge(dimension, target.x(), target.y(), target.z(),
                    entryYaw, nudge.preferredYaw, null);
            log("REMEMBER junction={} dimension={} existed={} arms=0", shortPos(target), dimension, existed);
            message(mc, existed ? "message.lane-assist-for-icys-better-horses.junction_already_saved"
                    : "message.lane-assist-for-icys-better-horses.junction_saved");
            return;
        }
        // Cycle within this entry's nudge: straight -> arm 1 -> ... -> straight.
        List<Float> choices = new ArrayList<>();
        choices.add(null);
        for (IntersectionScanner.Arm arm : arms) {
            choices.add(arm.yaw());
        }
        int index = 0;
        if (nudge.preferredYaw != null) {
            for (int i = 1; i < choices.size(); i++) {
                if (Math.abs(LaneFollower.wrapDegrees(choices.get(i) - nudge.preferredYaw)) <= 1.0F) {
                    index = i;
                    break;
                }
            }
        }
        Float next = choices.get((index + 1) % choices.size());
        List<Float> armYaws = new ArrayList<>();
        for (IntersectionScanner.Arm arm : arms) {
            armYaws.add(arm.yaw());
        }
        LaneAssistConfig.learnJunctionNudge(dimension, target.x(), target.y(), target.z(),
                entryYaw, next, armYaws);
        log("REMEMBER junction={} dimension={} existed={} preferredYaw={} arms={}",
                shortPos(target), dimension, existed, next, arms.size());
        if (next == null) {
            message(mc, "message.lane-assist-for-icys-better-horses.junction_mode_straight");
        } else {
            message(mc, "message.lane-assist-for-icys-better-horses.junction_mode_yaw",
                    String.format(java.util.Locale.ROOT, "%.0f", next.doubleValue()));
        }
    }

    /** True when a nudge already existed for this junction/entry before this press created one. */
    private boolean nudgesExistedBefore(String dimension, LanePath.GridPos target, float entryYaw) {
        return LaneAssistConfig.preferredYawForEntry(dimension, target.x(), target.y(), target.z(), entryYaw) != null
                || LaneAssistConfig.hasJunctionNudge(dimension, target.x(), target.y(), target.z());
    }

    /** The junction the remember key should apply to: current scan, recent scan, or an on-demand scan. */
    private LanePath.GridPos resolveJunctionTarget(AbstractHorse horse, LaneAssistConfig.Data cfg, Level level) {
        if (phase == Phase.COMMITTED && activeScan != null) {
            return activeScan.junction().at();
        }
        if (phase == Phase.APPROACH && approachScan != null) {
            return approachScan.junction().at();
        }
        if (phase == Phase.MANUAL && manualJunction != null) {
            return manualJunction.at();
        }
        if (lastSeenScan != null && horizontalDistance(horse.getX(), horse.getZ(),
                lastSeenScan.junction().at().centerX(), lastSeenScan.junction().at().centerZ())
                <= JUNCTION_REMEMBER_RANGE) {
            return lastSeenScan.junction().at();
        }
        // No recent scan nearby: do one on demand so the key also works right after mounting.
        BlockPos start = PathProbe.pathUnder(horse);
        if (start != null) {
            LanePath.PathView view = view(level);
            List<LanePath.GridPos> chain = LanePath.trace(view, grid(start), horse.getYRot(),
                    traceOptions(cfg)).chain();
            if (chain.size() >= 2) {
                IntersectionScanner.Scan scan = IntersectionScanner.scan(view, chain, horse.getYRot(),
                        cfg.intersectionApproachBlocks, scannerOptions(cfg));
                if (scan != null) {
                    lastSeenScan = scan;
                    if (horizontalDistance(horse.getX(), horse.getZ(),
                            scan.junction().at().centerX(), scan.junction().at().centerZ())
                            <= JUNCTION_REMEMBER_RANGE) {
                        return scan.junction().at();
                    }
                }
            }
        }
        return null;
    }

    /** Arms of the scan at {@code target} (current phase scan, last seen scan, or a fresh on-demand scan). */
    private List<IntersectionScanner.Arm> armsForTarget(AbstractHorse horse, LaneAssistConfig.Data cfg,
                                                         Level level, LanePath.GridPos target) {
        if (phase == Phase.COMMITTED && activeScan != null
                && sameJunction(activeScan.junction().at(), target)) {
            return activeScan.arms();
        }
        if (phase == Phase.APPROACH && approachScan != null
                && sameJunction(approachScan.junction().at(), target)) {
            return approachScan.arms();
        }
        if (phase == Phase.MANUAL && manualJunction != null
                && sameJunction(manualJunction.at(), target)) {
            return manualJunction.arms();
        }
        if (lastSeenScan != null && sameJunction(lastSeenScan.junction().at(), target)) {
            return lastSeenScan.arms();
        }
        BlockPos start = PathProbe.pathUnder(horse);
        if (start != null) {
            LanePath.PathView view = view(level);
            List<LanePath.GridPos> chain = LanePath.trace(view, grid(start), horse.getYRot(),
                    traceOptions(cfg)).chain();
            if (chain.size() >= 2) {
                IntersectionScanner.Scan scan = IntersectionScanner.scan(view, chain, horse.getYRot(),
                        cfg.intersectionApproachBlocks, scannerOptions(cfg));
                if (scan != null) {
                    lastSeenScan = scan;
                    if (sameJunction(scan.junction().at(), target)) {
                        return scan.arms();
                    }
                }
            }
        }
        return List.of();
    }

    private static boolean sameJunction(LanePath.GridPos a, LanePath.GridPos b) {
        double dx = a.x() - b.x();
        double dz = a.z() - b.z();
        return Math.abs(a.y() - b.y()) <= LaneAssistConfig.JUNCTION_MATCH_Y
                && dx * dx + dz * dz <= LaneAssistConfig.JUNCTION_MATCH_RADIUS * LaneAssistConfig.JUNCTION_MATCH_RADIUS;
    }

    /**
     * True when any screen is open. Lane following continues behind every UI
     * screen (pause menu, chat, inventories, Mod Menu, containers, ...):
     * disengaging on a screen change left Better Horses' cruise driving
     * straight ahead under the frozen look direction, which felt broken in
     * every menu. Toggle/remember keys and the movement-key yield are
     * already ignored while a screen is open (see tick), so nothing typed
     * or clicked in a menu can disarm or hand control back. In singleplayer,
     * Esc pauses the world itself and no client ticks run - unchanged.
     */
    private static boolean isPassiveScreen(Minecraft mc) {
        return mc.gui.screen() != null;
    }

    /** Toggle pressed while not riding: with persistent toggle, flip armed for the next mount. */
    private void handleOffHorseToggle(Minecraft mc, boolean toggled) {
        if (!toggled || !LaneAssistConfig.get().togglePersistent) {
            return;
        }
        armed = !armed;
        log("TOGGLE off-horse armed={}", armed);
        message(mc, armed ? "message.lane-assist-for-icys-better-horses.armed"
                : "message.lane-assist-for-icys-better-horses.disarmed");
    }

    /** Small particle markers over saved junctions/junction nudges near the horse. */
    private void drawJunctionMarkers(Minecraft mc, AbstractHorse horse, LaneAssistConfig.Data cfg, Level level) {
        if (!cfg.showJunctionMarkers || level.getGameTime() % 4L != 0L) {
            return;
        }
        String dimension = dimensionId(level);
        java.util.LinkedHashSet<String> drawn = new java.util.LinkedHashSet<>();
        java.util.function.Consumer<int[]> marker = cell -> {
            int x = cell[0];
            int y = cell[1];
            int z = cell[2];
            double dist = horizontalDistance(horse.getX(), horse.getZ(), x + 0.5D, z + 0.5D);
            if (dist > 64.0D || Math.abs(y - horse.getY()) > 8.0D) {
                return;
            }
            String key = x + "," + y + "," + z;
            if (!drawn.add(key)) {
                return;
            }
            mc.level.addParticle(ParticleTypes.END_ROD,
                    x + 0.5D, y + 1.8D, z + 0.5D, 0.0D, 0.0D, 0.0D);
            mc.level.addParticle(ParticleTypes.HAPPY_VILLAGER,
                    x + 0.5D, y + 1.2D, z + 0.5D, 0.0D, 0.0D, 0.0D);
        };
        if (cfg.straightJunctions != null) {
            for (LaneAssistConfig.JunctionMark mark : cfg.straightJunctions) {
                if (mark != null && dimension.equals(mark.dimension)) {
                    marker.accept(new int[]{mark.x, mark.y, mark.z});
                }
            }
        }
        for (LaneAssistConfig.Nudge nudge : LaneAssistConfig.nudges()) {
            if (nudge != null && nudge.enabled && LaneAssistConfig.NUDGE_JUNCTION.equals(nudge.kind)
                    && dimension.equals(nudge.dimension)) {
                marker.accept(new int[]{nudge.x, nudge.y, nudge.z});
            }
        }
    }

    /** Dotted particle line along learned bridge decks near the horse. */
    private void drawBridgeMarkers(Minecraft mc, AbstractHorse horse, LaneAssistConfig.Data cfg, Level level) {
        if (!cfg.showJunctionMarkers || level.getGameTime() % 4L != 0L) {
            return;
        }
        String dimension = dimensionId(level);
        for (LaneAssistConfig.Nudge nudge : LaneAssistConfig.nudges()) {
            if (nudge == null || !nudge.enabled || !LaneAssistConfig.NUDGE_BRIDGE.equals(nudge.kind)
                    || !dimension.equals(nudge.dimension)) {
                continue;
            }
            for (int[] cell : LaneAssistConfig.parsePoints(nudge.points)) {
                double dist = horizontalDistance(horse.getX(), horse.getZ(), cell[0] + 0.5D, cell[2] + 0.5D);
                if (dist > 64.0D || Math.abs(cell[1] - horse.getY()) > 8.0D) {
                    continue;
                }
                mc.level.addParticle(ParticleTypes.END_ROD,
                        cell[0] + 0.5D, cell[1] + 1.5D, cell[2] + 0.5D, 0.0D, 0.0D, 0.0D);
            }
        }
    }

    // ------------------------------------------------------------- nudge learning

    private void clearManualEntry() {
        manualEntryJunction = null;
        manualScan = null;
        manualEntryCaptured = false;
    }

    private void clearYieldEntry() {
        yieldEntryJunction = null;
        yieldScan = null;
        yieldEntryCaptured = false;
    }

    private void clearTraverse() {
        traverseCells.clear();
        traverseStart = null;
        traverseActive = false;
        traverseSawPathMiss = false;
    }

    /** Sample the driven traverse polyline (cells at least 2 blocks apart). */
    private void tickTraverseSample(AbstractHorse horse) {
        if (!traverseActive || traverseStart == null) {
            return;
        }
        int[] last = traverseCells.isEmpty() ? null : traverseCells.get(traverseCells.size() - 1);
        int bx = horse.blockPosition().getX();
        int by = horse.blockPosition().getY();
        int bz = horse.blockPosition().getZ();
        if (last == null || (last[0] - bx) * (last[0] - bx) + (last[2] - bz) * (last[2] - bz) >= 4) {
            traverseCells.add(new int[]{bx, by, bz});
        }
    }

    /**
     * Bridge learning state machine, run while the rider has control after a
     * yield: record the driven cells; when path is re-acquired further along
     * (and we really left the path in between), store a bridge nudge.
     */
    private void tickTraverseLearning(AbstractHorse horse, LaneAssistConfig.Data cfg, Level level) {
        if (!cfg.learnNudges) {
            return;
        }
        BlockPos path = PathProbe.pathUnder(horse);
        if (path == null) {
            traverseSawPathMiss = true;
            if (!traverseActive) {
                traverseActive = true;
                traverseStart = traverseCells.isEmpty() ? grid(horse.blockPosition()) : null;
            }
            return;
        }
        if (traverseActive && traverseSawPathMiss) {
            finishTraverse(horse, level, path, cfg);
        }
        clearTraverse();
    }

    private void finishTraverse(AbstractHorse horse, Level level, BlockPos endPath, LaneAssistConfig.Data cfg) {
        if (traverseStart == null || traverseCells.size() < 3) {
            return;
        }
        LanePath.GridPos start = traverseStart;
        LanePath.GridPos end = grid(endPath);
        double length = horizontalDistance(start.centerX(), start.centerZ(), end.centerX(), end.centerZ());
        if (length < 4.0D || length > 64.0D) {
            return;
        }
        List<int[]> points = new ArrayList<>();
        points.add(new int[]{start.x(), start.y(), start.z()});
        for (int[] cell : traverseCells) {
            points.add(new int[]{cell[0], cell[1], cell[2]});
        }
        points.add(new int[]{end.x(), end.y(), end.z()});
        String dimension = dimensionId(level);
        boolean changed = LaneAssistConfig.learnBridgeNudge(dimension,
                LaneAssistConfig.formatPoints(points), start.x(), start.z(), end.x(), end.z());
        log("BRIDGE learn start={} end={} cells={} changed={}", shortPos(start), shortPos(end), points.size(), changed);
        if (changed) {
            showNudgeLearnt("hud.lane-assist-for-icys-better-horses.nudge_bridge_detail",
                    start.x() + ", " + start.z(), end.x() + ", " + end.z());
        }
    }

    /** Learn the arm the rider took from manual junction mode (entry arm + exit heading). */
    private void learnJunctionFromManual(Minecraft mc, AbstractHorse horse, Level level,
                                         LanePath.GridPos junction, IntersectionScanner.Scan scan, float entryYaw) {
        float exitYaw = horse.getYRot();
        Float preferred = null;
        if (scan != null && !scan.arms().isEmpty()) {
            preferred = closestArmYaw(scan.arms(), exitYaw);
        }
        List<Float> armYaws = armYawsOf(scan);
        String dimension = dimensionId(level);
        boolean changed = LaneAssistConfig.learnJunctionNudge(dimension, junction.x(), junction.y(), junction.z(),
                entryYaw, preferred, armYaws);
        log("NUDGE learn junction={} entryYaw={} exitYaw={} preferred={} changed={}",
                shortPos(junction), fmt(entryYaw), fmt(exitYaw), preferred, changed);
        if (changed) {
            showNudgeLearnt("hud.lane-assist-for-icys-better-horses.nudge_junction_detail",
                    directionWordCapitalized(entryYaw, exitYaw), junction.x() + ", " + junction.z());
        }
    }

    /** Learn the arm the rider took after overriding a committed/approach junction with W/A/S/D. */
    private void learnJunctionFromYield(Minecraft mc, AbstractHorse horse, Level level, BlockPos reacquired) {
        if (yieldEntryJunction == null || yieldScan == null) {
            return;
        }
        float exitYaw = horse.getYRot();
        Float preferred = null;
        if (!yieldScan.arms().isEmpty()) {
            preferred = closestArmYaw(yieldScan.arms(), exitYaw);
        }
        List<Float> armYaws = armYawsOf(yieldScan);
        String dimension = dimensionId(level);
        boolean changed = LaneAssistConfig.learnJunctionNudge(dimension,
                yieldEntryJunction.x(), yieldEntryJunction.y(), yieldEntryJunction.z(),
                yieldEntryYaw, preferred, armYaws);
        log("NUDGE learn yield junction={} entryYaw={} exitYaw={} preferred={} changed={} reacquired={}",
                shortPos(yieldEntryJunction), fmt(yieldEntryYaw), fmt(exitYaw), preferred, changed,
                reacquired.toShortString());
        if (changed) {
            showNudgeLearnt("hud.lane-assist-for-icys-better-horses.nudge_junction_detail",
                    directionWordCapitalized(yieldEntryYaw, exitYaw),
                    yieldEntryJunction.x() + ", " + yieldEntryJunction.z());
        }
    }

    private static Float closestArmYaw(List<IntersectionScanner.Arm> arms, float yaw) {
        Float best = null;
        double bestDiff = Double.MAX_VALUE;
        for (IntersectionScanner.Arm arm : arms) {
            double diff = Math.abs(LaneFollower.wrapDegrees(arm.yaw() - yaw));
            if (diff < bestDiff) {
                bestDiff = diff;
                best = arm.yaw();
            }
        }
        return best;
    }

    private static List<Float> armYawsOf(IntersectionScanner.Scan scan) {
        List<Float> yaws = new ArrayList<>();
        if (scan != null) {
            for (IntersectionScanner.Arm arm : scan.arms()) {
                yaws.add(arm.yaw());
            }
        }
        return yaws;
    }

    /** "left" / "right" / "straight" / "back" for entry -> exit heading change. */
    private static String directionWord(float entryYaw, float exitYaw) {
        double turn = LaneAssistConfig.wrapDeg(exitYaw - entryYaw);
        double abs = Math.abs(turn);
        if (abs <= 45.0) {
            return "straight";
        }
        if (abs >= 135.0) {
            return "back";
        }
        return turn > 0 ? "right" : "left";
    }

    private static String directionWordCapitalized(float entryYaw, float exitYaw) {
        String word = directionWord(entryYaw, exitYaw);
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    private static String dimensionId(Level level) {
        return level.dimension().identifier().toString();
    }

    /**
     * Apply a learned/pinned junction nudge to a scan, per entry arm: a
     * preferred heading wins outright; a straight entry takes the arm closest
     * to the incoming travel direction.
     */
    private IntersectionScanner.Scan applyJunctionMemory(Level level, IntersectionScanner.Scan scan,
                                                         List<LanePath.GridPos> chain, float horseYaw) {
        if (scan == null) {
            return null;
        }
        LanePath.GridPos at = scan.junction().at();
        String dimension = dimensionId(level);
        float travelYaw = incomingYaw(chain, scan.junction().chainIndex(), horseYaw);
        if (LaneAssistConfig.hasJunctionNudge(dimension, at.x(), at.y(), at.z())) {
            Float preferredYaw = LaneAssistConfig.preferredYawForEntry(dimension, at.x(), at.y(), at.z(), travelYaw);
            IntersectionScanner.Scan result = preferredYaw != null
                    ? IntersectionScanner.preferHeading(scan, preferredYaw, "nudge heading")
                    : IntersectionScanner.preferStraight(scan, travelYaw);
            if (result.chosen() != null) {
                lastApplyUsedNudge = true;
                showNudgeFollowed("hud.lane-assist-for-icys-better-horses.nudge_junction_detail",
                        directionWordCapitalized(travelYaw, result.chosen().yaw()),
                        at.x() + ", " + at.z());
            }
            return result;
        }
        Float legacyYaw = LaneAssistConfig.preferredYawFor(dimension, at.x(), at.y(), at.z());
        if (legacyYaw != null) {
            IntersectionScanner.Scan result = IntersectionScanner.preferHeading(scan, legacyYaw, "remembered heading");
            if (result.chosen() != null) {
                lastApplyUsedNudge = true;
                showNudgeFollowed("hud.lane-assist-for-icys-better-horses.nudge_junction_detail",
                        directionWordCapitalized(travelYaw, result.chosen().yaw()),
                        at.x() + ", " + at.z());
            }
            return result;
        }
        return scan;
    }

    private static float incomingYaw(List<LanePath.GridPos> chain, int chainIndex, float fallbackYaw) {
        int index = Math.max(0, Math.min(chainIndex, chain.size() - 1));
        if (index > 0) {
            LanePath.GridPos from = chain.get(index - 1);
            LanePath.GridPos to = chain.get(index);
            double dx = to.x() - from.x();
            double dz = to.z() - from.z();
            if (dx * dx + dz * dz > 1.0E-9D) {
                return (float) Math.toDegrees(Math.atan2(-dx, dz));
            }
        }
        return fallbackYaw;
    }

    private static String armSummary(List<IntersectionScanner.Arm> arms) {
        StringBuilder builder = new StringBuilder();
        for (IntersectionScanner.Arm arm : arms) {
            builder.append(String.format("[yaw=%.0f len=%d%s] ", arm.yaw(), arm.length(),
                    arm.truncated() ? "+" : ""));
        }
        return builder.toString().trim();
    }

    private LanePath.PathView view(Level level) {
        CachedView view = new CachedView(level);
        view.loadBridgeCells(level);
        return view;
    }

    /**
     * Lane view with a per-tick cache. Trace and junction scan look at the same
     * blocks many times in one tick; each block is read from the world once.
     * Learned bridge polylines are injected as virtual path cells (with the
     * deck block's own surface top where the chunk is loaded), so the trace
     * and scanner flow over bridges they have learned - in either direction.
     */
    private static final class CachedView implements LanePath.PathView {
        private final Level level;
        private final java.util.Map<LanePath.GridPos, PathProbe.Surface> surfaces = new java.util.HashMap<>();
        private final java.util.Map<LanePath.GridPos, Double> tops = new java.util.HashMap<>();
        private final java.util.Map<LanePath.GridPos, Boolean> known = new java.util.HashMap<>();
        private final java.util.Set<LanePath.GridPos> bridgeCells = new java.util.HashSet<>();

        private CachedView(Level level) {
            this.level = level;
        }

        private void loadBridgeCells(Level level) {
            String dimension = dimensionId(level);
            for (LaneAssistConfig.Nudge nudge : LaneAssistConfig.nudges()) {
                if (nudge == null || !nudge.enabled || !LaneAssistConfig.NUDGE_BRIDGE.equals(nudge.kind)
                        || !dimension.equals(nudge.dimension)) {
                    continue;
                }
                for (int[] cell : LaneAssistConfig.parsePoints(nudge.points)) {
                    bridgeCells.add(new LanePath.GridPos(cell[0], cell[1], cell[2]));
                }
            }
        }

        private PathProbe.Surface surface(LanePath.GridPos pos) {
            PathProbe.Surface cached = surfaces.get(pos);
            if (cached != null) {
                return cached;
            }
            PathProbe.Surface result;
            if (bridgeCells.contains(pos)) {
                result = PathProbe.Surface.PATH;
            } else {
                BlockPos block = block(pos);
                if (!level.hasChunkAt(block)) {
                    result = PathProbe.Surface.NONE;
                } else {
                    result = PathProbe.surfaceAt(level, block);
                }
            }
            surfaces.put(pos, result);
            return result;
        }

        @Override
        public boolean isPath(LanePath.GridPos pos) {
            return surface(pos) == PathProbe.Surface.PATH;
        }

        @Override
        public boolean isRamp(LanePath.GridPos pos) {
            return surface(pos) == PathProbe.Surface.RAMP;
        }

        @Override
        public double surfaceTop(LanePath.GridPos pos) {
            Double cached = tops.get(pos);
            if (cached != null) {
                return cached;
            }
            BlockPos block = block(pos);
            double result = level.hasChunkAt(block)
                    ? PathProbe.surfaceTop(level, block)
                    : (double) block.getY();
            tops.put(pos, result);
            return result;
        }

        @Override
        public boolean isKnown(LanePath.GridPos pos) {
            Boolean cached = known.get(pos);
            if (cached == null) {
                cached = level.hasChunkAt(block(pos)) || bridgeCells.contains(pos);
                known.put(pos, cached);
            }
            return cached;
        }
    }

    private static LanePath.GridPos grid(BlockPos pos) {
        return new LanePath.GridPos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static LanePath.TraceOptions traceOptions(LaneAssistConfig.Data cfg) {
        return new LanePath.TraceOptions(cfg.scanLengthBlocks, cfg.gapBridgeBlocks,
                cfg.rampBudgetBlocks, cfg.maxStepUp, cfg.maxStepDown);
    }

    private static IntersectionScanner.Options scannerOptions(LaneAssistConfig.Data cfg) {
        return new IntersectionScanner.Options(
                Math.max(4, cfg.intersectionScanBlocks),
                Math.max(64, cfg.intersectionScanCells),
                Math.max(0.0D, cfg.intersectionDecisionMargin),
                cfg.gapBridgeBlocks, cfg.rampBudgetBlocks, cfg.maxStepUp, cfg.maxStepDown,
                Math.max(1, cfg.intersectionMinArmBlocks),
                Math.max(0, cfg.intersectionMergeBlocks));
    }

    private static double horizontalDistance(double x1, double z1, double x2, double z2) {
        double dx = x1 - x2;
        double dz = z1 - z2;
        return Math.hypot(dx, dz);
    }

    private void debugParticles(Minecraft mc, List<LanePath.GridPos> chain,
                                LanePath.Point target, double horseY) {
        if (mc.level == null) {
            return;
        }
        for (int i = 0; i < chain.size(); i += 2) {
            LanePath.GridPos pos = chain.get(i);
            mc.level.addParticle(ParticleTypes.HAPPY_VILLAGER,
                    pos.centerX(), pos.y() + 1.0D, pos.centerZ(), 0.0D, 0.0D, 0.0D);
        }
        if (phase == Phase.COMMITTED && activeScan != null && activeScan.chosen() != null) {
            for (LanePath.GridPos pos : activeScan.chosen().route()) {
                mc.level.addParticle(ParticleTypes.END_ROD,
                        pos.centerX(), pos.y() + 1.4D, pos.centerZ(), 0.0D, 0.0D, 0.0D);
            }
        }
        mc.level.addParticle(ParticleTypes.END_ROD,
                target.x(), horseY + 1.2D, target.z(), 0.0D, 0.0D, 0.0D);
    }

    private static String fmt(double value) {
        return String.format("%.1f", value);
    }

    private static String shortPos(LanePath.GridPos pos) {
        return pos.x() + "," + pos.y() + "," + pos.z();
    }

    private static String shortPos(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static void log(String format, Object... args) {
        if (!LaneAssistConfig.get().debugLog) {
            return;
        }
        LaneAssistForIcys.LOGGER.info("[lane] " + format, args);
    }

    private static BlockPos block(LanePath.GridPos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    private static void message(Minecraft mc, String key, Object... args) {
        if (!LaneAssistConfig.get().showMessages) {
            return;
        }
        mc.gui.chatListener().handleOverlay(Component.translatable(key, args));
    }

    private static void gaitMessage(Minecraft mc, int gear) {
        if (!LaneAssistConfig.get().showMessages) {
            return;
        }
        mc.gui.chatListener().handleOverlay(
                Component.translatable("message.icys-better-horses.gait." + GaitPolicy.gaitName(gear)));
    }
}
