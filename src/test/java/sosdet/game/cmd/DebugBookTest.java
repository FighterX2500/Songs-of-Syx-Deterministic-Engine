package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.junit.jupiter.api.Test;

/** The debug panels' saved world state (plan 0024): the boosters and the light. */
class DebugBookTest {

    @Test
    void theBoostersAndTheLightReadBackAsWritten() throws IOException {
        DebugBook b = new DebugBook();
        b.light(150);
        b.add(new DebugBook.Boost("CIVIC_DIPLOMACY", 2, 0, 10000, false, "cheat", DebugBook.ICON_ADMIN));
        b.add(new DebugBook.Boost("NOBLES_MAX", 0, 0, 10, false, "cheat", DebugBook.ICON_CANCEL));
        b.add(new DebugBook.Boost("CIVIC_DIPLOMACY", 2, 0, 10000, false, "cheat", DebugBook.ICON_ADMIN));
        DebugBook back = DebugBook.fromBytes(b.toBytes());
        assertEquals(150, back.light());
        assertEquals(b.boosts(), back.boosts());
        assertEquals(1, back.sameUpTo(0));
        assertEquals(1, back.sameUpTo(1));
        assertEquals(2, back.sameUpTo(2), "the same booster twice: the third is the second of its kind");
        assertEquals(-1, DebugBook.fromBytes(new DebugBook().toBytes()).light(), "a new game's: the game's own time");
    }

    @Test
    void aBookOfAnotherFormatOrWithBytesLeftOverIsRefused() {
        byte[] v = new DebugBook().toBytes();
        v[3] = 9; // the format version's last byte
        assertThrows(IOException.class, () -> DebugBook.fromBytes(v));
        byte[] w = new DebugBook().toBytes();
        byte[] longer = java.util.Arrays.copyOf(w, w.length + 1);
        assertThrows(IOException.class, () -> DebugBook.fromBytes(longer));
        assertThrows(IllegalArgumentException.class, () -> new DebugBook().light(301));
    }
}
