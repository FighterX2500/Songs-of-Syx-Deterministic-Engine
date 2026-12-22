package sosdet.game;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import game.save.Savable;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import world.army.AD;
import world.army.WDivRegionalAll;

/**
 * The conscripts each regional division has reserved (game 71.94's {@code WDivRegional.conscriptsReserved}), saved with
 * the world. Vanilla doesn't save them, yet the conscripts' saved "used" totals count them; a load then restarted every
 * reservation at 0 and the next request counted the men again, so each load took conscripts away for good. A session
 * loads the world after every battle, view and resync, so the section keeps a load transparent. The divisions'
 * "used" totals are saved already, so a load sets the reservations without counting them again. A save without the
 * section (vanilla, or before this engine version) leaves vanilla's 0.
 */
public final class GameReserved extends Savable {

    static final String KEY = "SOSDET_RESERVED";
    static final int VERSION = 1;
    /** After the values: vanilla's FileGetter.d refuses a file's last 8 bytes, and this may be the save's last section. */
    static final int END = 0x53445256; // "SDRV"
    /** Added by patch 96-cmd-world (the engine compiles against the vanilla jar), resolved at the first save or load. */
    private static final class Handles {
        static final Method SIZE = GameRelations.method(WDivRegionalAll.class, "sosdetSize");
        static final Method GET = GameRelations.method(WDivRegionalAll.class, "sosdetReserved", int.class);
        static final Method SET = GameRelations.method(WDivRegionalAll.class, "sosdetReserved", int.class, int.class);
        static final Method HASH = GameRelations.method(WDivRegionalAll.class, "sosdetReservedHash", long.class);
    }

    GameReserved() {
        super(KEY);
    }

    @Override
    protected void save(FilePutter file) {
        int n = (Integer) call(Handles.SIZE);
        int[] v = new int[n];
        for (int i = 0; i < n; i++) {
            v[i] = (Integer) call(Handles.GET, i);
        }
        write(file, v);
    }

    @Override
    protected void load(FileGetter file) throws IOException {
        int[] v = read(file);
        int n = (Integer) call(Handles.SIZE);
        if (v.length != n) {
            throw new IOException("SOSDET: reservations for " + v.length + " regional divisions, the save has " + n);
        }
        for (int i = 0; i < n; i++) {
            call(Handles.SET, i, v[i]);
        }
    }

    private static Object call(Method m, Object... args) {
        try {
            return m.invoke(AD.regional(), args);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: cannot call WDivRegionalAll." + m.getName() + GameRelations.GAME_VERSION, e);
        }
    }

    /** Into the world hash: each division's reservation. */
    static long hash(long h) {
        return (Long) call(Handles.HASH, h);
    }

    /** The section's layout: version, count, one value per division, end marker. */
    static void write(FilePutter file, int[] values) {
        file.i(VERSION);
        file.i(values.length);
        for (int v : values) {
            file.i(v);
        }
        file.i(END);
    }

    static int[] read(FileGetter file) throws IOException {
        int version = file.i();
        if (version != VERSION) {
            throw new IOException("SOSDET: a reservations section of version " + version + ", this engine reads " + VERSION);
        }
        int n = file.i();
        if (n < 0 || n > file.remainingInts()) {
            throw new IOException("SOSDET: a reservations section of " + n + " values");
        }
        int[] v = new int[n];
        for (int i = 0; i < n; i++) {
            v[i] = file.i();
            if (v[i] < 0 || v[i] > Short.MAX_VALUE) {
                throw new IOException("SOSDET: a reservation of " + v[i] + " men");
            }
        }
        if (file.i() != END) {
            throw new IOException("SOSDET: a reservations section without its end marker");
        }
        return v;
    }
}
