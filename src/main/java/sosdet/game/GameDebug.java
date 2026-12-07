package sosdet.game;

import java.io.IOException;

import game.save.Savable;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.game.cmd.Debug;
import sosdet.game.cmd.DebugBook;

/**
 * The world state the debug panels' entries made that vanilla's sections don't hold (plan 0024): their boosters and the
 * light test's time of day ({@link DebugBook}), saved with the world ({@link GameWorldLoad#KEYS}), so a resume, a
 * hot-join, a world resync and a view carry it. Loading it puts them into the game. A save without it (any one before)
 * holds none.
 */
public final class GameDebug extends Savable {

    static final String KEY = "SOSDET_DEBUG";
    /** After the book: vanilla's FileGetter.d refuses a file's last 8 bytes, and this may be the save's last section. */
    private static final int END = 0x53444442; // "SDDB"

    private DebugBook book = new DebugBook();

    GameDebug() {
        super(KEY);
    }

    /** This game's book. */
    public DebugBook book() {
        return book;
    }

    @Override
    protected void save(FilePutter file) {
        byte[] v = book.toBytes();
        file.i(v.length);
        file.bs(v);
        file.i(END);
    }

    @Override
    protected void load(FileGetter file) throws IOException {
        int n = file.i();
        if (n < 0 || n > 4 * file.remainingInts()) {
            throw new IOException("SOSDET: a debug section of " + n + " bytes");
        }
        byte[] v = new byte[n];
        file.bs(v);
        if (file.i() != END) {
            throw new IOException("SOSDET: a debug section without its end marker");
        }
        book = DebugBook.fromBytes(v);
        Debug.bookLoaded(book);
    }
}
