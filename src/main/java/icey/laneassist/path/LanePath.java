package icey.laneassist.path;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure lane following. No Minecraft types, so it can be unit tested on a
 * synthetic grid.
 *
 * <p>The chain follows the connected lane ahead of the horse, keeping straight
 * where several cells are available and turning when the lane turns. Short
 * sections of ramp blocks (slabs, stairs) and missing blocks can be crossed
 * (inclines, bridges, gates, road material changes).</p>
 *
 * <p>Junction decisions live in {@link IntersectionScanner}, so this follower
 * stays simple and predictable.</p>
 */
public final class LanePath {

    public record GridPos(int x, int y, int z) {
        public GridPos offset(int dx, int dy, int dz) {
            return new GridPos(x + dx, y + dy, z + dz);
        }

        public double centerX() {
            return x + 0.5D;
        }

        public double centerZ() {
            return z + 0.5D;
        }
    }

    /** A continuous point in world space (block centres, not block indices). */
    public record Point(double x, double z) {}

    public interface PathView {
        boolean isPath(GridPos pos);

        /** Slab/stair style blocks usable as a ramp between path blocks. */
        default boolean isRamp(GridPos pos) {
            return false;
        }

        /** Top of the block's collision shape, in world Y. */
        default double surfaceTop(GridPos pos) {
            return pos.y() + 1.0D;
        }

        /** False when the chunk at this position is not loaded on the client. */
        default boolean isKnown(GridPos pos) {
            return true;
        }
    }

    /** Limits for one trace. */
    public record TraceOptions(int maxSteps, int gapBridgeBlocks, int rampBudget,
                               double maxStepUp, double maxStepDown) {}

    public record TraceResult(List<GridPos> chain) {}

    private static final int[][] DIRS = {
            {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}
    };
    private static final int[] DYS = {0, 1, -1};

    private LanePath() {}

    /** Walk the lane forward from {@code start}, keeping the straightest way at forks. */
    public static TraceResult trace(PathView view, GridPos start, float yawDeg, TraceOptions options) {
        List<GridPos> chain = new ArrayList<>();
        chain.add(start);
        Set<GridPos> visited = new HashSet<>();
        visited.add(start);

        double dirX = -Math.sin(Math.toRadians(yawDeg));
        double dirZ = Math.cos(Math.toRadians(yawDeg));

        GridPos current = start;
        int rampRun = 0;
        for (int step = 0; step < options.maxSteps(); step++) {
            double currentTop = view.surfaceTop(current);
            GridPos next = nextStraight(view, current, currentTop, visited, dirX, dirZ, rampRun, options);
            if (next == null) {
                next = jumpGap(view, current, currentTop, visited, dirX, dirZ, options);
                if (next == null) {
                    break;
                }
            }

            double stepX = next.x() - current.x();
            double stepZ = next.z() - current.z();
            double length = Math.hypot(stepX, stepZ);
            if (length > 1.0E-6D) {
                dirX = stepX / length;
                dirZ = stepZ / length;
            }

            rampRun = view.isPath(next) ? 0 : rampRun + 1;
            chain.add(next);
            visited.add(next);
            current = next;
        }
        return new TraceResult(chain);
    }

    private static GridPos nextStraight(PathView view, GridPos current, double currentTop,
                                        Set<GridPos> visited, double dirX, double dirZ,
                                        int rampRun, TraceOptions options) {
        GridPos best = null;
        double bestStraight = -0.5D;
        for (int[] dir : DIRS) {
            double length = Math.hypot(dir[0], dir[1]);
            double straightness = (dir[0] * dirX + dir[1] * dirZ) / length;
            if (straightness <= bestStraight) {
                continue;
            }
            for (int dy : DYS) {
                GridPos candidate = current.offset(dir[0], dy, dir[1]);
                if (visited.contains(candidate)) {
                    continue;
                }
                boolean path = view.isPath(candidate);
                boolean ramp = view.isRamp(candidate);
                if (!path && !ramp) {
                    continue;
                }
                if (!path && rampRun >= options.rampBudget()) {
                    continue;
                }
                double delta = view.surfaceTop(candidate) - currentTop;
                if (delta > options.maxStepUp() || delta < -options.maxStepDown()) {
                    continue;
                }
                best = candidate;
                bestStraight = straightness;
                break;
            }
        }
        return best;
    }

    private static GridPos jumpGap(PathView view, GridPos current, double currentTop,
                                   Set<GridPos> visited, double dirX, double dirZ,
                                   TraceOptions options) {
        if (options.gapBridgeBlocks() <= 0) {
            return null;
        }
        for (int distance = 2; distance <= options.gapBridgeBlocks() + 1; distance++) {
            int dx = (int) Math.round(dirX * distance);
            int dz = (int) Math.round(dirZ * distance);
            if (dx == 0 && dz == 0) {
                continue;
            }
            for (int dy : DYS) {
                GridPos candidate = current.offset(dx, dy, dz);
                if (visited.contains(candidate) || !view.isPath(candidate)) {
                    continue;
                }
                double delta = view.surfaceTop(candidate) - currentTop;
                if (delta <= options.maxStepUp() && delta >= -options.maxStepDown()) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * Pick the point {@code lookahead} steps along the chain and re-centre it on
     * the lane's cross-section, so the horse aims at the middle of wide roads.
     */
    public static Point corridorCenter(PathView view, List<GridPos> chain, int lookahead) {
        if (chain.isEmpty()) {
            return new Point(0.0D, 0.0D);
        }
        int index = Math.min(Math.max(lookahead, 0), chain.size() - 1);
        GridPos point = chain.get(index);
        GridPos prev = chain.get(Math.max(0, index - 1));

        double dx = point.x() - prev.x();
        double dz = point.z() - prev.z();
        double length = Math.hypot(dx, dz);
        if (length < 1.0E-6D) {
            return new Point(point.centerX(), point.centerZ());
        }

        double perpX = -dz / length;
        double perpZ = dx / length;

        double sum = 0.0D;
        int count = 0;
        for (int offset = -2; offset <= 2; offset++) {
            int bx = (int) Math.floor(point.centerX() + perpX * offset);
            int bz = (int) Math.floor(point.centerZ() + perpZ * offset);
            if (view.isPath(new GridPos(bx, point.y(), bz))) {
                sum += offset;
                count++;
            }
        }

        double centerOffset = count == 0 ? 0.0D : sum / count;
        return new Point(point.centerX() + perpX * centerOffset,
                point.centerZ() + perpZ * centerOffset);
    }

    /**
     * Maximum absolute yaw deviation (degrees) along the next {@code lookahead}
     * segments relative to {@code currentYaw}. Used for pre-emptive corner
     * braking so the horse slows before entering a bend instead of after.
     */
    public static float maxBendAhead(List<GridPos> chain, float currentYaw, int lookahead) {
        if (chain.size() < 3 || lookahead <= 0) {
            return 0.0F;
        }
        int end = Math.min(chain.size() - 1, lookahead);
        float maxBend = 0.0F;
        for (int i = 0; i < end; i++) {
            GridPos a = chain.get(i);
            GridPos b = chain.get(i + 1);
            double dx = b.x() - a.x();
            double dz = b.z() - a.z();
            if (dx * dx + dz * dz < 1.0E-6D) {
                continue;
            }
            float segYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float diff = Math.abs(LaneFollower.wrapDegrees(segYaw - currentYaw));
            if (diff > maxBend) {
                maxBend = diff;
            }
        }
        return maxBend;
    }

    /**
     * Whether the traced chain forms a smooth, continuous, gap-free straight
     * stretch long enough to safely allow gallop (max speed).
     */
    public static boolean isOpenStraight(List<GridPos> chain, float currentYaw,
                                         int requiredBlocks, double maxBendDeg) {
        int needed = Math.max(2, requiredBlocks);
        if (chain.size() < needed) {
            return false;
        }
        // Reject stretches containing a jumped gap (large step between cells).
        for (int i = 0; i < needed - 1; i++) {
            GridPos a = chain.get(i);
            GridPos b = chain.get(i + 1);
            double stepDist = Math.hypot(b.x() - a.x(), b.z() - a.z());
            if (stepDist > 1.8D) {
                return false;
            }
        }
        return maxBendAhead(chain, currentYaw, needed - 1) <= maxBendDeg;
    }
}
