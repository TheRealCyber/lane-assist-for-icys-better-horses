package icey.laneassist;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CartPolicyTest {

    @Test
    void mapsCartTypeNamesSafelyAcrossBetterHorsesVersions() {
        assertEquals(CartPolicy.CartKind.NONE, CartPolicy.fromTypeName(false, "WAGON"));
        assertEquals(CartPolicy.CartKind.BUGGY, CartPolicy.fromTypeName(true, null));
        assertEquals(CartPolicy.CartKind.BUGGY, CartPolicy.fromTypeName(true, "BUGGY"));
        assertEquals(CartPolicy.CartKind.WAGON, CartPolicy.fromTypeName(true, "WAGON"));
        assertEquals(CartPolicy.CartKind.COACH, CartPolicy.fromTypeName(true, "COACH"));
    }

    @Test
    void largerCartsTurnSlowerAndNeedMoreJunctionRoom() {
        float noneTurn = CartPolicy.turnScale(CartPolicy.CartKind.NONE, 0.65, 0.50, 0.40);
        float buggyTurn = CartPolicy.turnScale(CartPolicy.CartKind.BUGGY, 0.65, 0.50, 0.40);
        float wagonTurn = CartPolicy.turnScale(CartPolicy.CartKind.WAGON, 0.65, 0.50, 0.40);
        float coachTurn = CartPolicy.turnScale(CartPolicy.CartKind.COACH, 0.65, 0.50, 0.40);
        assertEquals(1.0F, noneTurn);
        assertTrue(buggyTurn > wagonTurn && wagonTurn > coachTurn);

        assertEquals(0, CartPolicy.extraApproachBlocks(CartPolicy.CartKind.NONE));
        assertTrue(CartPolicy.extraApproachBlocks(CartPolicy.CartKind.COACH)
                > CartPolicy.extraApproachBlocks(CartPolicy.CartKind.WAGON));
        assertTrue(CartPolicy.extraClearBlocks(CartPolicy.CartKind.COACH)
                > CartPolicy.extraClearBlocks(CartPolicy.CartKind.WAGON));
    }

    @Test
    void maxGearClampsToValidRange() {
        assertEquals(4, CartPolicy.maxGear(CartPolicy.CartKind.NONE, 3, 2, 2, 4));
        assertEquals(3, CartPolicy.maxGear(CartPolicy.CartKind.BUGGY, 3, 2, 2, 4));
        assertEquals(2, CartPolicy.maxGear(CartPolicy.CartKind.WAGON, 3, 2, 2, 4));
        assertEquals(2, CartPolicy.maxGear(CartPolicy.CartKind.COACH, 3, 2, 2, 4));
        assertEquals(1, CartPolicy.maxGear(CartPolicy.CartKind.WAGON, 3, 0, 2, 4));
    }
}
