package sosdet.ext;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** The humans API without a session: single player, one human in slot 0, as in vanilla (engine ADR 0006). */
class HumansTest {

    @Test
    void singlePlayerHasOneHumanInSlotZeroAndNothingSwaps() {
        assertFalse(Humans.session());
        assertFalse(Humans.inWorldPart());
        assertFalse(Humans.inCityPart());
        int[] slots = Humans.slots();
        assertArrayEquals(new int[] {0}, slots);
        slots[0] = 9;
        assertEquals(0, Humans.slot(0), "slots() is a copy");
        assertEquals(1, Humans.count());
        assertEquals(0, Humans.current());
        assertEquals(0, Humans.local());
        assertEquals(0, Humans.index());
        assertEquals(0, Humans.swap(5), "no session: nothing changes");
        assertEquals(0, Humans.current());
        assertFalse(Humans.retired(0));
        assertFalse(Humans.dormant(0));
        assertEquals(16, Humans.MAX);
        assertThrows(IllegalArgumentException.class, () -> Humans.index("not a faction"));
    }
}
