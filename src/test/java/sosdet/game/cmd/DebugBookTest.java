package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.junit.jupiter.api.Test;

/** The debug panels' saved state (plan 0024): the world's boosters and light, the city's flags. */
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
    void aBookOfAnotherFormatOrWithBytesLeftOverIsRefused() throws IOException {
        byte[] v = new DebugBook().toBytes();
        v[3] = 9; // the format version's last byte
        assertThrows(IOException.class, () -> DebugBook.fromBytes(v));
        byte[] w = new DebugBook().toBytes();
        byte[] longer = java.util.Arrays.copyOf(w, w.length + 1);
        assertThrows(IOException.class, () -> DebugBook.fromBytes(longer));
        assertThrows(IllegalArgumentException.class, () -> new DebugBook().light(301));
        java.io.ByteArrayOutputStream bad = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(bad)) {
            out.writeInt(DebugBook.VERSION);
            out.writeInt(400); // a light test time past the slider's 300
            out.writeInt(0);
        }
        assertThrows(IOException.class, () -> DebugBook.fromBytes(bad.toByteArray()), "a bad save is an IOException");
    }

    @Test
    void theCitysFlagsReadBackAsWritten() throws IOException {
        for (boolean comp : new boolean[] {false, true}) {
            for (boolean crime : new boolean[] {false, true}) {
                assertArrayEquals(new boolean[] {comp, crime}, DebugBook.cityFromBytes(DebugBook.cityBytes(comp, crime)));
            }
        }
        assertThrows(IOException.class, () -> DebugBook.cityFromBytes(new byte[] {2, 0, 0}));
        assertThrows(IOException.class, () -> DebugBook.cityFromBytes(new byte[] {1, 2, 0}));
    }
}
