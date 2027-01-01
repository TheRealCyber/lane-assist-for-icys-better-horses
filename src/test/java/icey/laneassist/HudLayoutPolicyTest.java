package icey.laneassist;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HudLayoutPolicyTest {

    @Test
    void hotbarHalfWidthGrowsWithExpandedSlotCounts() {
        assertEquals(91, HudLayoutPolicy.hotbarHalfWidth(9));
        assertEquals(91, HudLayoutPolicy.hotbarHalfWidth(5));
        assertEquals(121, HudLayoutPolicy.hotbarHalfWidth(12));
    }

    @Test
    void badgesSitOutsideHotbarAndAttachmentsWhenSpaceAllows() {
        int guiW = 640;
        int guiH = 360;
        int half = HudLayoutPolicy.hotbarHalfWidth(9);

        HudLayoutPolicy.Box right = HudLayoutPolicy.placeRightBadge(
                guiW, guiH, half, HudLayoutPolicy.ATTACK_INDICATOR_RESERVE, 70, 24, 6);
        assertEquals(guiW / 2 + 91 + 24 + 6, right.x());
        assertEquals(guiH - 24, right.y());

        HudLayoutPolicy.Box left = HudLayoutPolicy.placeLeftBadge(
                guiW, guiH, half, HudLayoutPolicy.OFFHAND_RESERVE, 100, 24, 6);
        assertEquals(guiW / 2 - 91 - 29 - 6 - 100, left.x());
        assertEquals(guiH - 24, left.y());
    }

    @Test
    void badgesStackAboveHotbarOnNarrowWindowsWithoutOverlapping() {
        int guiW = 240;
        int guiH = 200;
        int half = HudLayoutPolicy.hotbarHalfWidth(12);

        HudLayoutPolicy.Box right = HudLayoutPolicy.placeRightBadge(guiW, guiH, half, 0, 120, 24, 6);
        HudLayoutPolicy.Box left = HudLayoutPolicy.placeLeftBadge(guiW, guiH, half, 0, 130, 24, 6);
        assertTrue(right.y() < guiH - HudLayoutPolicy.STATUS_BAR_RESERVE);
        assertTrue(left.y() < guiH - HudLayoutPolicy.STATUS_BAR_RESERVE);

        HudLayoutPolicy.Box adjusted = HudLayoutPolicy.avoidOverlap(left, 130, 24, right, 120, 24, 6);
        assertTrue(adjusted.y() + 24 <= right.y());
    }
}
