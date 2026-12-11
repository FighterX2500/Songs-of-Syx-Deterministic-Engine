package sosdet.game;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;

/** The regional divisions' reserved conscripts in the save (game 71.94): save, load, the same values. */
class GameReservedTest {

    @TempDir
    Path dir;

    private FileGetter saved(int[] values, int extraInt) throws IOException {
        Path file = dir.resolve("reserved.bin");
        FilePutter p = new FilePutter(file, 1 << 12);
        GameReserved.write(p, values);
        p.i(extraInt); // what follows in the save
        p.save();
        return new FileGetter(file);
    }

    @Test
    void theReservationsComeBackAsSaved() throws IOException {
        int[] v = {0, 120, 7, 0, Short.MAX_VALUE};
        assertArrayEquals(v, GameReserved.read(saved(v, 42)));
    }

    @Test
    void noDivisionsIsAnEmptySection() throws IOException {
        assertArrayEquals(new int[0], GameReserved.read(saved(new int[0], 42)));
    }

    @Test
    void aBadSectionIsRefused() throws IOException {
        assertThrows(IOException.class, () -> GameReserved.read(saved(new int[] {-1}, 42)));
        Path file = dir.resolve("other.bin");
        FilePutter p = new FilePutter(file, 64);
        p.i(GameReserved.VERSION + 1);
        p.i(0);
        p.i(GameReserved.END);
        p.i(0);
        p.save();
        assertThrows(IOException.class, () -> GameReserved.read(new FileGetter(file)));
    }
}
