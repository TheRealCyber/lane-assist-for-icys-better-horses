package icey.laneassist;

import icey.laneassist.path.LanePath;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanePathTest {

    private static final LanePath.TraceOptions OPTIONS =
            new LanePath.TraceOptions(8, 0, 4, 1.0D, 2.0D);

    /** Rows are z, characters are x, '#' is a path block, all at y = 0. */
    private static LanePath.PathView grid(String... rows) {
        Set<LanePath.GridPos> blocks = new HashSet<>();
        for (int z = 0; z < rows.length; z++) {
            for (int x = 0; x < rows[z].length(); x++) {
                if (rows[z].charAt(x) == '#') {
                    blocks.add(new LanePath.GridPos(x, 0, z));
                }
            }
        }
        return blocks::contains;
    }

    /** View with explicit path and ramp blocks and realistic surface heights. */
    private static final class TestView implements LanePath.PathView {
        final Set<LanePath.GridPos> paths = new HashSet<>();
        final Set<LanePath.GridPos> ramps = new HashSet<>();

        @Override
        public boolean isPath(LanePath.GridPos pos) {
            return paths.contains(pos);
        }

        @Override
        public boolean isRamp(LanePath.GridPos pos) {
            return ramps.contains(pos);
        }

        @Override
        public double surfaceTop(LanePath.GridPos pos) {
            if (paths.contains(pos)) {
                return pos.y() + 0.9375D; // dirt path is 15/16 high
            }
            if (ramps.contains(pos)) {
                return pos.y() + 0.5D; // bottom slab
            }
            return pos.y();
        }
    }

    private static final float EAST = -90.0F; // facing +X
    private static final float NORTH = 180.0F; // facing -Z

    @Test
    void followsAStraightLine() {
        LanePath.PathView view = grid("#######");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST, OPTIONS).chain();

        assertEquals(7, chain.size());
        assertEquals(new LanePath.GridPos(6, 0, 0), chain.get(chain.size() - 1));
    }

    @Test
    void turnsAroundACorner() {
        LanePath.PathView view = grid(
                "###",
                "..#",
                "..#");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST, OPTIONS).chain();

        assertTrue(chain.contains(new LanePath.GridPos(2, 0, 1)));
        assertEquals(new LanePath.GridPos(2, 0, 2), chain.get(chain.size() - 1));
    }

    @Test
    void prefersStraightAtJunction() {
        LanePath.PathView view = grid(
                "..#..",
                "..#..",
                "#####",
                "..#..",
                "..#..");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(2, 0, 4), NORTH, OPTIONS).chain();

        assertTrue(chain.contains(new LanePath.GridPos(2, 0, 1)));
        assertFalse(chain.contains(new LanePath.GridPos(1, 0, 2)));
        assertFalse(chain.contains(new LanePath.GridPos(3, 0, 2)));
    }

    @Test
    void bridgesSmallGaps() {
        LanePath.PathView view = grid("##..##");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST,
                new LanePath.TraceOptions(8, 2, 4, 1.0D, 2.0D)).chain();

        assertTrue(chain.contains(new LanePath.GridPos(4, 0, 0)));
    }

    @Test
    void bridgesLongBridgeDeckWhenBudgetAllows() {
        // A 6-block non-path deck (bridge) between path blocks.
        LanePath.PathView view = grid("##......##");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST,
                new LanePath.TraceOptions(12, 8, 4, 1.0D, 2.0D)).chain();
        assertTrue(chain.contains(new LanePath.GridPos(8, 0, 0)));

        List<LanePath.GridPos> shortChain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST,
                new LanePath.TraceOptions(12, 2, 4, 1.0D, 2.0D)).chain();
        assertEquals(new LanePath.GridPos(1, 0, 0), shortChain.get(shortChain.size() - 1));
    }

    @Test
    void doesNotBridgeWithoutBudget() {
        LanePath.PathView view = grid("##..##");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST, OPTIONS).chain();

        assertEquals(new LanePath.GridPos(1, 0, 0), chain.get(chain.size() - 1));
    }

    @Test
    void centresOnAWideRoad() {
        LanePath.PathView view = grid(
                "##",
                "##",
                "##",
                "##",
                "##");
        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), 0.0F, OPTIONS).chain();
        LanePath.Point target = LanePath.corridorCenter(view, chain, 2);

        assertEquals(1.0D, target.x(), 1.0E-6D);
        assertEquals(2.5D, target.z(), 1.0E-6D);
    }

    @Test
    void climbsASlabRamp() {
        TestView view = new TestView();
        for (int x = 0; x <= 2; x++) {
            view.paths.add(new LanePath.GridPos(x, 0, 0));
        }
        view.ramps.add(new LanePath.GridPos(3, 1, 0));
        for (int x = 4; x <= 6; x++) {
            view.paths.add(new LanePath.GridPos(x, 1, 0));
        }

        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST, OPTIONS).chain();

        assertTrue(chain.contains(new LanePath.GridPos(3, 1, 0)));
        assertTrue(chain.contains(new LanePath.GridPos(5, 1, 0)));
    }

    @Test
    void refusesATooSteepRamp() {
        TestView view = new TestView();
        for (int x = 0; x <= 2; x++) {
            view.paths.add(new LanePath.GridPos(x, 0, 0));
        }
        view.ramps.add(new LanePath.GridPos(3, 2, 0)); // +1.5625 from the path top
        for (int x = 4; x <= 6; x++) {
            view.paths.add(new LanePath.GridPos(x, 2, 0));
        }

        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST, OPTIONS).chain();

        assertEquals(new LanePath.GridPos(2, 0, 0), chain.get(chain.size() - 1));
    }

    @Test
    void rampBudgetLimitsRampRun() {
        TestView view = new TestView();
        view.paths.add(new LanePath.GridPos(0, 0, 0));
        for (int x = 1; x <= 5; x++) {
            view.ramps.add(new LanePath.GridPos(x, 0, 0));
        }
        view.paths.add(new LanePath.GridPos(6, 0, 0));

        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 0), EAST,
                new LanePath.TraceOptions(8, 0, 2, 1.0D, 2.0D)).chain();

        assertEquals(3, chain.size());
    }

    @Test
    void keepsStraightRampOnAWideRoad() {
        TestView view = new TestView();
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) {
                view.paths.add(new LanePath.GridPos(x, 0, z));
            }
        }
        view.ramps.add(new LanePath.GridPos(3, 1, 1));
        for (int x = 4; x <= 6; x++) {
            view.paths.add(new LanePath.GridPos(x, 1, 1));
        }

        List<LanePath.GridPos> chain = LanePath.trace(
                view, new LanePath.GridPos(0, 0, 1), EAST, OPTIONS).chain();

        assertTrue(chain.contains(new LanePath.GridPos(3, 1, 1)));
    }

    @Test
    void openStraightAcceptsLongStraightAndRejectsCurvesGapsOrShortChains() {
        List<LanePath.GridPos> straight = new java.util.ArrayList<>();
        for (int z = 0; z < 16; z++) {
            straight.add(new LanePath.GridPos(0, 64, z));
        }
        assertTrue(LanePath.isOpenStraight(straight, 0.0F, 14, 12.0D));
        assertEquals(0.0F, LanePath.maxBendAhead(straight, 0.0F, 12), 0.01F);

        assertFalse(LanePath.isOpenStraight(straight.subList(0, 8), 0.0F, 14, 12.0D));

        List<LanePath.GridPos> curved = new java.util.ArrayList<>(straight.subList(0, 10));
        for (int x = 1; x <= 6; x++) {
            curved.add(new LanePath.GridPos(x, 64, 9));
        }
        assertFalse(LanePath.isOpenStraight(curved, 0.0F, 14, 12.0D));
        assertTrue(LanePath.maxBendAhead(curved, 0.0F, 14) > 80.0F);

        List<LanePath.GridPos> gapped = new java.util.ArrayList<>(straight.subList(0, 6));
        for (int z = 9; z < 19; z++) {
            gapped.add(new LanePath.GridPos(0, 64, z));
        }
        assertFalse(LanePath.isOpenStraight(gapped, 0.0F, 14, 12.0D));
    }

    @Test
    void smoothedBendDoesNotSpikeOnGentleDiagonalRoads() {
        // Alternating E/SE steps form a gentle ~22 deg diagonal road; smoothed
        // bend stays well below the 45 deg single-step spike.
        List<LanePath.GridPos> diagonal = new java.util.ArrayList<>();
        int x = 0;
        for (int z = 0; z < 16; z++) {
            if (z % 2 == 1) {
                x++;
            }
            diagonal.add(new LanePath.GridPos(x, 64, z));
        }
        float bend = LanePath.maxBendAhead(diagonal, -22.5F, 12);
        assertTrue(bend < 20.0F, "expected gentle diagonal bend < 20, got " + bend);
        assertTrue(LanePath.isOpenStraight(diagonal, -22.5F, 14, 20.0D));
    }

    @Test
    void maxDropAheadDetectsSteepDropsOnly() {
        TestView view = new TestView();
        List<LanePath.GridPos> chain = new java.util.ArrayList<>();
        for (int z = 0; z < 6; z++) {
            int y = z >= 3 ? 62 : 64;
            LanePath.GridPos p = new LanePath.GridPos(0, y, z);
            view.paths.add(p);
            chain.add(p);
        }
        assertEquals(2.0D, LanePath.maxDropAhead(view, chain, 5), 0.01D);
    }

}
