package icey.laneassist;

/**
 * Pure positioning rules for the right status badge and left nudge badge.
 * Keeps both badges cleanly outside the hotbar (including offhand slot,
 * hotbar attack indicator, and any widened slot count), and gracefully
 * stacks them above the hotbar on narrow windows without overlapping.
 */
public final class HudLayoutPolicy {

    public record Box(int x, int y) {}

    public static final int MIN_HOTBAR_HALF_WIDTH = 91;
    public static final int SLOT_WIDTH = 20;
    public static final int OFFHAND_RESERVE = 29;
    public static final int ATTACK_INDICATOR_RESERVE = 24;
    public static final int STATUS_BAR_RESERVE = 48;

    private HudLayoutPolicy() {}

    /** Half-width of the hotbar in GUI pixels (at least vanilla's 91px). */
    public static int hotbarHalfWidth(int slotCount) {
        return Math.max(MIN_HOTBAR_HALF_WIDTH, (Math.max(1, slotCount) * SLOT_WIDTH + 2) / 2);
    }

    /**
     * Place the status badge to the right of the hotbar (and any right-side
     * attachment), falling back above the right side of the hotbar/bars when
     * the window is too narrow.
     */
    public static Box placeRightBadge(int guiWidth, int guiHeight, int hotbarHalfWidth,
                                      int rightReserve, int boxWidth, int boxHeight, int gap) {
        int hotbarRight = guiWidth / 2 + hotbarHalfWidth + Math.max(0, rightReserve);
        int x = hotbarRight + gap;
        if (x + boxWidth <= guiWidth - 2) {
            return new Box(x, Math.max(2, guiHeight - boxHeight));
        }
        int fallbackX = Math.max(2, guiWidth - boxWidth - 2);
        int fallbackY = Math.max(2, guiHeight - STATUS_BAR_RESERVE - boxHeight - gap);
        return new Box(fallbackX, fallbackY);
    }

    /**
     * Place the nudge badge to the left of the hotbar (and any left-side
     * attachment such as the offhand slot), falling back above the left side
     * of the hotbar/bars when the window is too narrow.
     */
    public static Box placeLeftBadge(int guiWidth, int guiHeight, int hotbarHalfWidth,
                                     int leftReserve, int boxWidth, int boxHeight, int gap) {
        int hotbarLeft = guiWidth / 2 - hotbarHalfWidth - Math.max(0, leftReserve);
        int x = hotbarLeft - gap - boxWidth;
        if (x >= 2) {
            return new Box(x, Math.max(2, guiHeight - boxHeight));
        }
        int fallbackY = Math.max(2, guiHeight - STATUS_BAR_RESERVE - boxHeight - gap);
        return new Box(2, fallbackY);
    }

    /**
     * If both badges overlap (possible only on very narrow windows where both
     * fell back above the hotbar), lift the left badge above the right one.
     */
    public static Box avoidOverlap(Box left, int leftW, int leftH,
                                   Box right, int rightW, int rightH, int gap) {
        boolean xOverlap = left.x() < right.x() + rightW && left.x() + leftW > right.x();
        boolean yOverlap = left.y() < right.y() + rightH && left.y() + leftH > right.y();
        if (!xOverlap || !yOverlap) {
            return left;
        }
        return new Box(left.x(), Math.max(2, right.y() - leftH - gap));
    }
}
