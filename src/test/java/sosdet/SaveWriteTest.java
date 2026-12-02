package sosdet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.InflaterInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** N5 (playtest 2026-11-29): a save's file written on a thread of its own, in vanilla's format. */
class SaveWriteTest {

    @TempDir
    Path dir;

    /** Vanilla's load: inflate, the length as 4 bytes, then that many bytes of state. */
    private static byte[] read(Path file) throws IOException {
        try (InputStream in = new InflaterInputStream(Files.newInputStream(file));
                DataInputStream data = new DataInputStream(in)) {
            byte[] state = new byte[data.readInt()];
            data.readFully(state);
            assertEquals(-1, data.read(), "nothing after the state");
            return state;
        }
    }

    private static SaveWrite await(SaveWrite w) throws InterruptedException {
        long deadline = System.nanoTime() + 10 * Pacer.SECOND;
        while (!w.done() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(w.done(), "written within 10 s");
        return w;
    }

    @Test
    void theFileHoldsTheStateAsVanillaWritesIt() throws Exception {
        byte[] state = new byte[3_000_000];
        for (int i = 0; i < state.length; i++) {
            state[i] = (byte) (i * 31 / 7);
        }
        Path file = dir.resolve("MP Test.save");
        SaveWrite w = await(SaveWrite.start(file, state, 2_000_000, 1_500_000));
        assertNull(w.failure());
        assertTrue(w.writeMillis() >= 0);
        assertEquals(1.5, w.stateMillis(), 1e-9);
        assertEquals(2_000_000, w.bytes());
        byte[] want = java.util.Arrays.copyOf(state, 2_000_000);
        assertArrayEquals(want, read(file), "only the bytes up to the state's length");
        assertFalse(Files.exists(dir.resolve("MP Test.save.part")), "the partial file is moved to the name");

        ByteArrayOutputStream vanilla = new ByteArrayOutputStream();
        SaveWrite.write(vanilla, want, want.length);
        assertArrayEquals(vanilla.toByteArray(), Files.readAllBytes(file));
    }

    @Test
    void aFileThatCantBeWrittenIsAFailureAndTakesNoName() throws Exception {
        Path file = dir.resolve("missing folder").resolve("x.save");
        SaveWrite w = await(SaveWrite.start(file, new byte[10], 10, 0));
        assertNotNull(w.failure());
        assertEquals(-1, w.writeMillis());
        assertFalse(Files.exists(file));
    }
}
