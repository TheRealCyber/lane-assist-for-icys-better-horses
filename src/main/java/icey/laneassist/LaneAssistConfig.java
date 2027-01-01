package icey.laneassist;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Simple JSON config. Values are plain fields on {@link Data} so Gson can
 * round-trip them without any registry.
 */
public final class LaneAssistConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir()
            .resolve("lane-assist-for-icys-better-horses.json");
    /** Pre-1.0.0 config location (mod id before the rename); migrated on first load. */
    private static final Path OLD_FILE = FabricLoader.getInstance().getConfigDir()
            .resolve("iceys-horse-lane-assist.json");

    private static Data data = new Data();

    /**
     * One-time upgrade: pre-1.1 {@code straightJunctions} marks become
     * straight junction nudges (entry-agnostic), so saved junctions and the
     * J-key decisions keep working inside the nudges list.
     */
    private static void migrateStraightJunctions(Data loaded) {
        if (loaded.straightJunctions == null || loaded.straightJunctions.isEmpty()) {
            return;
        }
        boolean migrated = false;
        for (JunctionMark mark : loaded.straightJunctions) {
            if (mark == null) {
                continue;
            }
            Nudge nudge = new Nudge();
            nudge.kind = NUDGE_JUNCTION;
            nudge.dimension = mark.dimension;
            nudge.x = mark.x;
            nudge.y = mark.y;
            nudge.z = mark.z;
            nudge.entryYaw = null;
            nudge.preferredYaw = mark.preferredYaw;
            loaded.nudges.add(nudge);
            migrated = true;
        }
        if (migrated) {
            loaded.straightJunctions = new ArrayList<>();
        }
    }

    private LaneAssistConfig() {}

    public static Data get() {
        return data;
    }

    public static void load() {
        try {
            if (!Files.exists(FILE) && Files.exists(OLD_FILE)) {
                Files.createDirectories(FILE.getParent());
                Files.copy(OLD_FILE, FILE);
                LaneAssistForIcys.LOGGER.info("Migrated config {} -> {}", OLD_FILE, FILE);
            }
            if (Files.exists(FILE)) {
                try (Reader reader = Files.newBufferedReader(FILE)) {
                    Data loaded = GSON.fromJson(reader, Data.class);
                    if (loaded != null) {
                        data = loaded;
                        if (data.straightJunctions == null) {
                            data.straightJunctions = new ArrayList<>();
                        }
                        if (data.extraPathBlocks == null) {
                            data.extraPathBlocks = new ArrayList<>();
                        }
                        if (data.excludedPathBlocks == null) {
                            data.excludedPathBlocks = new ArrayList<>();
                        }
                        if (data.nudges == null) {
                            data.nudges = new ArrayList<>();
                        }
                        migrateStraightJunctions(data);
                    }
                }
            } else {
                save();
            }
        } catch (Exception exception) {
            LaneAssistForIcys.LOGGER.warn("Could not read {}, using defaults", FILE, exception);
        }
    }

    public static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer writer = Files.newBufferedWriter(FILE)) {
                GSON.toJson(data, writer);
            }
        } catch (Exception exception) {
            LaneAssistForIcys.LOGGER.warn("Could not write {}", FILE, exception);
        }
    }

    /** Deep copy through Gson so new config fields are never missed. */
    public static Data copyOf(Data source) {
        Data copy = GSON.fromJson(GSON.toJson(source), Data.class);
        return copy != null ? copy : new Data();
    }

    /** Replace the live config with a copy of {@code updated} and write it to disk. */
    public static void apply(Data updated) {
        data = copyOf(updated);
        if (data.extraPathBlocks == null) {
            data.extraPathBlocks = new ArrayList<>();
        }
        if (data.excludedPathBlocks == null) {
            data.excludedPathBlocks = new ArrayList<>();
        }
        save();
        // Custom road blocks may have changed: rebuild the probe's resolved sets.
        icey.laneassist.path.PathProbe.refreshRoadBlocks();
    }

    /** Horizontal radius (blocks) within which two junction centres are the same junction. */
    public static final double JUNCTION_MATCH_RADIUS = 3.0D;
    /** Vertical tolerance (blocks) for matching a remembered junction. */
    public static final int JUNCTION_MATCH_Y = 2;

    // ------------------------------------------------------------------ nudges

    /** Kinds of learned nudge: a junction decision, or a bridge traverse. */
    public static final String NUDGE_JUNCTION = "junction";
    public static final String NUDGE_BRIDGE = "bridge";

    /**
     * One learned nudge. Junction nudges are per entry arm (the arm you came in
     * on): {@code entryYaw} identifies it, {@code preferredYaw} is the absolute
     * heading taken (null = always go straight from that entry), and
     * {@code armYaws} snapshots the scanned arms so the decision can be edited
     * later without riding there. Bridge nudges carry the driven polyline in
     * {@code points} (sampled cells, first/last are the path endpoints).
     */
    public static final class Nudge {
        public String kind = NUDGE_JUNCTION;
        public String dimension = "";
        public int x;
        public int y;
        public int z;
        /** Junction entry identified by the arm heading you arrived on (junctions only). */
        public Float entryYaw;
        /** Absolute heading taken (junctions only; null = straight from this entry). */
        public Float preferredYaw;
        /** Scanned arm headings snapshot (junctions only). */
        public List<Float> armYaws = new ArrayList<>();
        /** Driven polyline cells "x,y,z;x,y,z;..." (bridges only). */
        public String points = "";
        /** Whether this nudge applies (bridges can be disabled instead of deleted). */
        public boolean enabled = true;
        /** Bridge far endpoint (bridges only; x/y/z hold the near endpoint). */
        public int x2;
        public int z2;
    }

    /** All nudges (junctions + bridges) in config order. */
    public static List<Nudge> nudges() {
        if (data.nudges == null) {
            data.nudges = new ArrayList<>();
        }
        return data.nudges;
    }

    /** Wrap an angle to [-180, 180). */
    public static double wrapDeg(double deg) {
        double w = (deg + 180.0) % 360.0;
        if (w < 0) {
            w += 360.0;
        }
        return w - 180.0;
    }

    private static boolean sameJunctionPos(Nudge n, String dimension, int x, int y, int z) {
        if (n == null || !dimension.equals(n.dimension) || Math.abs(n.y - y) > JUNCTION_MATCH_Y) {
            return false;
        }
        double dx = n.x - x;
        double dz = n.z - z;
        return dx * dx + dz * dz <= JUNCTION_MATCH_RADIUS * JUNCTION_MATCH_RADIUS;
    }

    /**
     * The junction nudge for this junction + entry arm (entry headings within
     * 30 degrees count as the same arm), creating a straight placeholder when
     * absent. Entry {@code null} matches any entry (null-preference only).
     */
    public static Nudge findOrCreateJunctionNudge(String dimension, int x, int y, int z, Float entryYaw) {
        Nudge fallback = null;
        for (Nudge n : nudges()) {
            if (!NUDGE_JUNCTION.equals(n.kind) || !sameJunctionPos(n, dimension, x, y, z)) {
                continue;
            }
            if (entryYaw == null || n.entryYaw == null) {
                if (fallback == null) {
                    fallback = n;
                }
                continue;
            }
            if (Math.abs(wrapDeg(n.entryYaw - entryYaw)) <= 30.0) {
                return n;
            }
        }
        if (entryYaw == null) {
            return fallback;
        }
        Nudge created = new Nudge();
        created.kind = NUDGE_JUNCTION;
        created.dimension = dimension;
        created.x = x;
        created.y = y;
        created.z = z;
        created.entryYaw = entryYaw;
        nudges().add(created);
        return created;
    }

    /** The straight-placeholder junction nudge at a position, or null. */
    public static Nudge findJunctionNudge(String dimension, int x, int y, int z) {
        return findOrCreateJunctionNudge(dimension, x, y, z, null);
    }

    /**
     * Record/replace a junction decision for an entry arm. {@code preferredYaw}
     * null means always straight from that entry. {@code armYaws} is the scan
     * snapshot used to offer choices later. Returns true when new/changed.
     */
    public static boolean learnJunctionNudge(String dimension, int x, int y, int z, Float entryYaw,
                                             Float preferredYaw, List<Float> armYaws) {
        Nudge n = findOrCreateJunctionNudge(dimension, x, y, z, entryYaw);
        boolean changed = !java.util.Objects.equals(n.preferredYaw, preferredYaw)
                || (armYaws != null && !armYaws.isEmpty() && !armYaws.equals(n.armYaws))
                || (n.entryYaw == null && entryYaw != null);
        n.preferredYaw = preferredYaw;
        if (armYaws != null && !armYaws.isEmpty()) {
            n.armYaws = new ArrayList<>(armYaws);
        }
        save();
        return changed;
    }

    /**
     * Absolute (or straight) decision for a scan at a junction approached with
     * {@code travelYaw}: the matching entry's preferred heading when set, else
     * the entry nudge itself (straight). Null when nothing is remembered.
     */
    public static Float preferredYawForEntry(String dimension, int x, int y, int z, float travelYaw) {
        Nudge bestSpecific = null;
        double bestDiff = Double.MAX_VALUE;
        Nudge entryAgnostic = null;
        for (Nudge n : nudges()) {
            if (!NUDGE_JUNCTION.equals(n.kind) || !sameJunctionPos(n, dimension, x, y, z)) {
                continue;
            }
            if (n.entryYaw == null) {
                if (entryAgnostic == null) {
                    entryAgnostic = n;
                }
                continue;
            }
            double diff = Math.abs(wrapDeg(n.entryYaw - travelYaw));
            if (diff < bestDiff) {
                bestDiff = diff;
                bestSpecific = n;
            }
        }
        if (bestSpecific != null && bestDiff <= 45.0) {
            return bestSpecific.preferredYaw;
        }
        return entryAgnostic == null ? null : entryAgnostic.preferredYaw;
    }

    /** Whether any enabled junction nudge exists near a position. */
    public static boolean hasJunctionNudge(String dimension, int x, int y, int z) {
        for (Nudge n : nudges()) {
            if (NUDGE_JUNCTION.equals(n.kind) && n.enabled && sameJunctionPos(n, dimension, x, y, z)) {
                return true;
            }
        }
        return false;
    }

    /** Replace the bridge nudge between two endpoints, or add a new one. Returns true when new/changed. */
    public static boolean learnBridgeNudge(String dimension, String points, int x1, int z1, int x2, int z2) {
        for (Nudge n : nudges()) {
            if (!NUDGE_BRIDGE.equals(n.kind) || !dimension.equals(n.dimension) || n.points == null || n.points.isEmpty()) {
                continue;
            }
            int[] ends = bridgeEnds(n.points);
            if (ends == null) {
                continue;
            }
            boolean sameEnds = (near(ends[0], ends[1], x1, z1) && near(ends[2], ends[3], x2, z2))
                    || (near(ends[0], ends[1], x2, z2) && near(ends[2], ends[3], x1, z1));
            if (sameEnds) {
                boolean changed = !points.equals(n.points) || !n.enabled;
                n.points = points;
                n.enabled = true;
                save();
                return changed;
            }
        }
        Nudge created = new Nudge();
        created.kind = NUDGE_BRIDGE;
        created.dimension = dimension;
        if (!points.isEmpty()) {
            int firstComma = points.indexOf(';');
            String first = firstComma >= 0 ? points.substring(0, firstComma) : points;
            int lastSemi = points.lastIndexOf(';');
            String last = lastSemi >= 0 && lastSemi + 1 < points.length() ? points.substring(lastSemi + 1) : first;
            int[] a = parseCell(first);
            int[] b = parseCell(last);
            if (a != null) {
                created.x = a[0];
                created.y = a[1];
                created.z = a[2];
            }
            if (b != null) {
                created.x2 = b[0];
                created.z2 = b[2];
            }
        }
        created.points = points;
        nudges().add(created);
        save();
        return true;
    }

    private static boolean near(int ax, int az, int bx, int bz) {
        return Math.abs(ax - bx) <= 2 && Math.abs(az - bz) <= 2;
    }

    /** First/last cell (x,z) of a bridge polyline, or null when unparseable. */
    public static int[] bridgeEnds(String points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        int firstComma = points.indexOf(';');
        String first = firstComma >= 0 ? points.substring(0, firstComma) : points;
        int lastSemi = points.lastIndexOf(';');
        String last = lastSemi >= 0 && lastSemi + 1 < points.length() ? points.substring(lastSemi + 1) : first;
        int[] a = parseCell(first);
        int[] b = parseCell(last);
        if (a == null || b == null) {
            return null;
        }
        return new int[]{a[0], a[2], b[0], b[2]};
    }

    /** Parse one "x,y,z" cell. */
    public static int[] parseCell(String cell) {
        if (cell == null) {
            return null;
        }
        String[] parts = cell.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parse a bridge polyline into cells, skipping malformed entries. */
    public static List<int[]> parsePoints(String points) {
        List<int[]> cells = new ArrayList<>();
        if (points == null || points.isEmpty()) {
            return cells;
        }
        for (String cell : points.split(";")) {
            int[] parsed = parseCell(cell);
            if (parsed != null) {
                cells.add(parsed);
            }
        }
        return cells;
    }

    /** Format cells as a bridge polyline. */
    public static String formatPoints(List<int[]> cells) {
        StringBuilder builder = new StringBuilder();
        for (int[] cell : cells) {
            if (builder.length() > 0) {
                builder.append(';');
            }
            builder.append(cell[0]).append(',').append(cell[1]).append(',').append(cell[2]);
        }
        return builder.toString();
    }

    /** Whether any junction is remembered at a position (straight or specific heading). */
    public static boolean rememberStraight(String dimension, int x, int y, int z) {
        return hasJunctionNudge(dimension, x, y, z) || findStraight(dimension, x, y, z) != null;
    }

    public static boolean isRememberedStraight(String dimension, int x, int y, int z) {
        return hasJunctionNudge(dimension, x, y, z);
    }

    /** The saved mark near a position (straightJunctions legacy list), or null. */
    public static JunctionMark findStraightMark(String dimension, int x, int y, int z) {
        return findStraight(dimension, x, y, z);
    }

    /**
     * Preferred absolute arm heading (degrees) for a remembered junction, or
     * {@code null} when it should simply go straight (or is not remembered).
     */
    public static Float preferredYawFor(String dimension, int x, int y, int z) {
        JunctionMark mark = findStraight(dimension, x, y, z);
        return mark == null ? null : mark.preferredYaw;
    }

    /** Set (or clear, with {@code null}) the preferred heading of a saved junction and persist it. */
    public static void setPreferredYaw(JunctionMark mark, Float preferredYaw) {
        if (mark == null) {
            return;
        }
        mark.preferredYaw = preferredYaw;
        Nudge nudge = findJunctionNudge(mark.dimension, mark.x, mark.y, mark.z);
        if (nudge != null) {
            nudge.preferredYaw = preferredYaw;
        }
        save();
    }

    /** Forget one saved junction (and its nudges) and persist the change. */
    public static boolean removeStraight(JunctionMark mark) {
        if (mark == null) {
            return false;
        }
        boolean removed = false;
        if (data.straightJunctions != null) {
            removed = data.straightJunctions.remove(mark);
        }
        boolean removedNudges = nudges().removeIf(n -> NUDGE_JUNCTION.equals(n.kind)
                && sameJunctionPos(n, mark.dimension, mark.x, mark.y, mark.z));
        if (removed || removedNudges) {
            save();
        }
        return removed || removedNudges;
    }

    private static JunctionMark findStraight(String dimension, int x, int y, int z) {
        if (data.straightJunctions == null) {
            return null;
        }
        for (JunctionMark mark : data.straightJunctions) {
            if (mark == null || !dimension.equals(mark.dimension) || Math.abs(mark.y - y) > JUNCTION_MATCH_Y) {
                continue;
            }
            double dx = mark.x - x;
            double dz = mark.z - z;
            if (dx * dx + dz * dz <= JUNCTION_MATCH_RADIUS * JUNCTION_MATCH_RADIUS) {
                return mark;
            }
        }
        return null;
    }

    /**
     * One junction the rider asked lane assist to remember. A {@code null}
     * {@link #preferredYaw} means "always go straight" (the arm closest to the
     * incoming travel direction); a value means "take the arm closest to this
     * absolute heading".
     */
    public static final class JunctionMark {
        public String dimension = "";
        public int x;
        public int y;
        public int z;
        public Float preferredYaw;

        public JunctionMark() {}

        public JunctionMark(String dimension, int x, int y, int z) {
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    public static final class Data {

        /**
         * Allow the top gear (gallop) while lane assist is armed. Off by
         * default: gallop is blocked and the horse drops to canter.
         */
        public boolean dangerousMode = false;

        /** Only steer while a gait gear is selected (the cruise control is on). */
        public boolean requireCruise = true;

        /**
         * Stay armed across dismounts (session only): remounting starts armed at
         * halt and lane assist re-engages as soon as a gear is selected again.
         */
        public boolean togglePersistent = true;

        /** How many path blocks ahead the horse aims for. */
        public int lookaheadBlocks = 4;

        /** How far the path is traced every tick. */
        public int scanLengthBlocks = 12;

        /** Ticks the horse may stay off the path (corner cutting, gaps) before releasing. */
        public int pathGraceTicks = 15;

        /**
         * How many blocks of missing path the trace may bridge in a straight line
         * (for example across a bridge deck that is not made of path blocks).
         */
        public int gapBridgeBlocks = 8;

        /** How many slab/stair blocks in a row may be crossed as a ramp between paths. */
        public int rampBudgetBlocks = 4;

        /** Tallest climb (in blocks) the trace accepts between two lane blocks. */
        public double maxStepUp = 1.0D;

        /** Deepest drop (in blocks) the trace accepts between two lane blocks. */
        public double maxStepDown = 2.0D;

        /** Shift the gait down when a bend is sharper than this. */
        public boolean cornerGearDown = true;

        public double cornerGearDownAngle = 32.0D;
        public double cornerStraightenAngle = 14.0D;

        /** Ticks of straight riding before the gear shifted down in a bend is restored. */
        public int cornerRestoreTicks = 20;

        /** Ticks between automatic gear shifts. */
        public int cornerShiftCooldownTicks = 8;

        /**
         * Handle real intersections: slow to walk, pick the longest road, or
         * roll on in manual mode at walk until a road is picked up again.
         */
        public boolean intersectionsEnabled = true;

        /** How far (in blocks) before a junction the horse slows to walk and evaluates it. */
        public int intersectionApproachBlocks = 10;

        /** How far along each outgoing arm the longest-road search looks (blocks). */
        public int intersectionScanBlocks = 64;

        /** Maximum lane cells explored per arm while searching. */
        public int intersectionScanCells = 2048;

        /** The longest road must beat the runner-up by at least this many blocks to be chosen. */
        public double intersectionDecisionMargin = 6.0D;

        /** Outgoing arms shorter than this many blocks are not treated as a road choice. */
        public int intersectionMinArmBlocks = 6;

        /** Distance (in blocks) from the junction that counts as clear of it. */
        public double intersectionClearBlocks = 5.0D;

        /**
         * Outgoing arms that reconnect within this many blocks of the junction
         * are one road split around an obstacle, not two choices. 0 disables merging.
         */
        public int intersectionMergeBlocks = 16;

        /** Lane blocks ahead needed before manual riding counts as a road again. */
        public int manualPathMinBlocks = 4;

        /**
         * Treat full top slabs (wood/stone slab decks) and full-height stairs as
         * road surface, so bridges built from them are followed instead of
         * detected as "not a road". Half slabs keep the ramp rules.
         */
        public boolean slabsAsRoad = true;

        /**
         * Learn nudges from your driving: junction decisions you make in manual
         * mode, and bridge traverses you drive end to end. Always announced in
         * the action bar; turn off to stop learning (existing nudges remain).
         */
        public boolean learnNudges = true;

        /**
         * Auto-walk with gear (default on): selecting a gear makes the horse
         * walk on its own (Better Horses cruise). Off: gearing only sets the
         * speed cap - the horse stands still and you drive with W/A/S/D.
         * The Auto-walk key (Y) toggles this same value, so key and config
         * screen always stay in sync.
         */
        public boolean autoWalkWithGear = true;

        /** Ticks without progress before lane assist releases the horse. */
        public int stuckReleaseTicks = 40;

        /**
         * Cap manual W/A/S/D riding speed to the last selected gear (for example
         * canter stays canter instead of full vanilla speed). Also applies while
         * lane assist is disarmed.
         */
        public boolean capManualSpeedToGear = true;

        /** Show the small state badge next to the hotbar (Armed / Active / Manual / Capped). */
        public boolean showHudBadge = true;

        /** Show the separate left-side Nudge Learnt / Nudge Followed HUD badge. */
        public boolean showNudgeHud = true;

        /** How long (seconds) the left-side Nudge HUD badge stays visible. */
        public double nudgeHudSeconds = 4.5D;

        /** Horizontal pixel offset applied to both HUD badges (positive = right). */
        public int hudOffsetX = 0;

        /** Vertical pixel offset applied to both HUD badges (positive = up). */
        public int hudOffsetY = 0;

        /**
         * Target gear when committing through a junction using a saved/learnt
         * nudge: 0 = keep current gear, 1 = walk, 2 = trot (default), 3 = canter.
         */
        public int nudgeFollowedGear = 2;

        /**
         * Smart gallop (max speed): even with Dangerous Mode on, only allow
         * gallop when the road ahead is smooth, straight, and junction-free.
         */
        public boolean smartGallop = true;

        /** Straight, gap-free blocks required ahead before gallop is allowed. */
        public int gallopOpenBlocks = 14;

        /** Maximum bend (degrees) allowed within the gallop lookahead stretch. */
        public double gallopMaxBendAngle = 20.0D;

        /**
         * Better cornering: keeps speed high through gentle/medium bends, only
         * slows down on sharp turns, narrow corridors, or steep drops, and
         * biases steering away from walls/fences on turns to prevent clipping.
         */
        public boolean betterCornering = true;

        /** Enable cart/wagon/coach-specific steering, junction margins, and gear caps. */
        public boolean cartsEnabled = true;

        /** Highest lane-assist gear when pulling a buggy cart (1=walk..4=gallop). */
        public int cartBuggyMaxGear = 3;

        /** Highest lane-assist gear when pulling a wagon (1=walk..4=gallop). */
        public int cartWagonMaxGear = 2;

        /** Highest lane-assist gear when pulling a coach (1=walk..4=gallop). */
        public int cartCoachMaxGear = 2;

        /** Turn-rate multiplier while pulling a buggy cart. */
        public double cartTurnScaleBuggy = 0.65D;

        /** Turn-rate multiplier while pulling a wagon. */
        public double cartTurnScaleWagon = 0.50D;

        /** Turn-rate multiplier while pulling a coach. */
        public double cartTurnScaleCoach = 0.40D;

        /** Mark saved junctions nearby with particles while riding (visualise remembered junctions). */
        public boolean showJunctionMarkers = true;

        /**
         * Legacy pre-1.1 saved junctions; migrated into {@link #nudges} on load
         * and kept empty afterwards (field retained so old files still parse).
         */
        public List<JunctionMark> straightJunctions = new ArrayList<>();

        /** Learned nudges: junction decisions (per entry arm) and bridge traverses. */
        public List<Nudge> nudges = new ArrayList<>();

        /**
         * Extra block ids (for example {@code minecraft:stone_bricks}) counted as
         * road/path blocks, on top of the built-in path tag. Managed with the
         * Road Blocks selector in the settings screen.
         */
        public List<String> extraPathBlocks = new ArrayList<>();

        /** Built-in road block ids the rider excluded (never counted as road). */
        public List<String> excludedPathBlocks = new ArrayList<>();

        /** Spawn particles along the traced path (dev aid). */
        public boolean debugParticles = false;

        /** Log lane state once a second while engaged (dev aid). */
        public boolean debugLog = false;

        public boolean showMessages = true;
    }
}
