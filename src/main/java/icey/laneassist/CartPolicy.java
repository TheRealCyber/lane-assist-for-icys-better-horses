package icey.laneassist;

import org.jetbrains.annotations.Nullable;

/**
 * Pure behavioral adjustments for horses pulling Better Horses carts, wagons,
 * and coaches. Kept free of Minecraft and Better Horses enum references so it
 * works identically on Better Horses 2.1.8 (no {@code COACH}) and 2.5.1+.
 */
public final class CartPolicy {

    public enum CartKind {
        NONE,
        BUGGY,
        WAGON,
        COACH
    }

    private CartPolicy() {}

    /** Map a Better Horses {@code CartType.name()} safely to a {@link CartKind}. */
    public static CartKind fromTypeName(boolean hasCartGear, @Nullable String typeName) {
        if (!hasCartGear) {
            return CartKind.NONE;
        }
        if (typeName == null) {
            return CartKind.BUGGY;
        }
        return switch (typeName) {
            case "COACH" -> CartKind.COACH;
            case "WAGON" -> CartKind.WAGON;
            default -> CartKind.BUGGY;
        };
    }

    /** Turn-rate multiplier applied per tick while pulling a cart. */
    public static float turnScale(CartKind kind, double buggyScale, double wagonScale, double coachScale) {
        double raw = switch (kind) {
            case BUGGY -> buggyScale;
            case WAGON -> wagonScale;
            case COACH -> coachScale;
            case NONE -> 1.0D;
        };
        return (float) Math.clamp(raw, 0.2D, 1.0D);
    }

    /** Extra blocks before a junction to start slowing down for a trailing cart. */
    public static int extraApproachBlocks(CartKind kind) {
        return switch (kind) {
            case BUGGY -> 2;
            case WAGON -> 4;
            case COACH -> 6;
            case NONE -> 0;
        };
    }

    /** Extra blocks past a junction before restoring speed so the cart clears the turn. */
    public static double extraClearBlocks(CartKind kind) {
        return switch (kind) {
            case BUGGY -> 2.0D;
            case WAGON -> 4.0D;
            case COACH -> 7.0D;
            case NONE -> 0.0D;
        };
    }

    /** Highest gear permitted while lane assist steers with this cart attached. */
    public static int maxGear(CartKind kind, int buggyMax, int wagonMax, int coachMax, int topGear) {
        int raw = switch (kind) {
            case BUGGY -> buggyMax;
            case WAGON -> wagonMax;
            case COACH -> coachMax;
            case NONE -> topGear;
        };
        return Math.clamp(raw, 1, Math.max(1, topGear));
    }

    /** Short HUD label suffix for the active cart type, or empty when unhitched. */
    public static String hudLabel(CartKind kind) {
        return switch (kind) {
            case BUGGY -> "Cart";
            case WAGON -> "Wagon";
            case COACH -> "Coach";
            case NONE -> "";
        };
    }
}
