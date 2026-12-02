package sosdet.game;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import game.GAME;
import game.battle.state.BattleState;
import game.battle.state.BattleStateExiter;
import game.battle.state.BattleStateResult;
import game.battle.thread.general.Strategos2000;
import game.battle.thread.general.offence.Strategos2000UpdaterOffense;
import game.save.GameLoader;
import game.save.GameSaver;
import settlement.main.SETT;
import snake2d.util.file.FilePutter;
import snake2d.util.misc.ACTION;
import view.main.VIEW;

/**
 * Saving and loading a game at a resync step (hook B14), and the state vanilla's save leaves out: the battle's
 * throne timer and progress flags, and the AI general's timers and {@code flanking} value (which only matter when
 * the general runs on every PC, in-step). One reflected member each (AGENTS.md "Adapter Boundary").
 */
public final class GameResync {

    private static final String VERSION = " (SOSDET supports Songs of Syx V71, build 71.44)";
    private static final Method SAVE = method(GameSaver.class, "save", FilePutter.class);
    private static final Field PUTTER_OBJECT = field(FilePutter.class, "object");
    private static final Field PUTTER_BUFFER = field(FilePutter.class, "buffer");
    private static final Field THRONE_TIMER = field(BattleState.class, "throneTimer");
    private static final Field DEPLOYING = field(BattleState.class, "deploying");
    private static final Field CONCLUDED = field(BattleState.class, "concluded");
    private static final Field RESOLVE = field(BattleState.class, "resolve");
    private static final Field PREV_UPDATE = field(Strategos2000.class, "prevUpdate");
    private static final Field OLD_DIVS = field(Strategos2000.class, "oldDivs");
    private static final Field OFFENSE = field(Strategos2000.class, "offense");
    private static final Field CONTEXT = field(Strategos2000UpdaterOffense.class, "c");
    private static final Field FLANKING = field(className("game.battle.thread.general.offence.Context"), "flanking");
    /** The save's own size limit, as vanilla's GameSaver uses. */
    private static final int SAVE_BYTES_PER_TILE = 120;
    /** Where {@link #capture} puts the battle's {@code concluded}. */
    private static final int CONCLUDED_AT = 1 + 8;
    private static final ACTION NO_PROGRESS = () -> { };

    private GameResync() {
    }

    /** Saves the running game to {@code file} through the game's own save pipeline, without the save screen. */
    public static void save(Path file) {
        try {
            Files.deleteIfExists(file);
            FilePutter putter = new FilePutter(file, SAVE_BYTES_PER_TILE * SETT.TAREA);
            SAVE.invoke(GAME.saver(), putter);
            if (!putter.zip(NO_PROGRESS)) {
                throw new IllegalStateException("SOSDET: cannot write the resync save " + file);
            }
        } catch (IOException | IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot save the resync to " + file, e);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: the game's save failed for " + file, e.getCause());
        }
    }

    /**
     * The running game's save for {@code file}, taken through the game's own save pipeline, without the save screen,
     * and not yet compressed or written: the buffer vanilla's {@code FilePutter.zip} writes, its bytes up to its
     * position. Vanilla's save also runs two full garbage collections, which this leaves to the collector.
     */
    public static ByteBuffer saveState(Path file) {
        try {
            FilePutter putter = new FilePutter(file, SAVE_BYTES_PER_TILE * SETT.TAREA);
            SAVE.invoke(GAME.saver(), putter);
            ((ObjectOutputStream) get(PUTTER_OBJECT, putter)).flush(); // as FilePutter.zip, before it reads the buffer
            return (ByteBuffer) get(PUTTER_BUFFER, putter);
        } catch (IOException | IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot save the game to " + file, e);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: the game's save failed for " + file, e.getCause());
        }
    }

    /** Loads {@code file}; once the game is set, runs {@code afterSet}, then restores {@code state} (from {@link #capture}). */
    public static void load(Path file, Runnable afterSet, byte[] state) {
        GAME.BATTLE_THREADS().pause(); // the game being replaced keeps no job running (the host's general)
        new GameLoader(file) {
            @Override
            public void doAfterSet() {
                afterSet.run();
                apply(state);
            }
        }.set();
    }

    /**
     * Loads the local battle saved in {@code file} on the battle's PC or a watcher's, and reopens it: no save holds a
     * {@code BattleState}. {@code exiter} is the one {@link #exiter()} kept, or null for a watcher, whose battle never
     * exits; {@code state} is from {@link #captureLocal} (plan 0017, SOS-109).
     */
    public static void loadLocal(Path file, Object exiter, byte[] state) {
        BattleStateExiter e = exiter != null ? (BattleStateExiter) exiter : new BattleStateExiter() {
            @Override
            public void afterExit(BattleStateResult res) {
                throw new IllegalStateException("SOSDET: a watcher's battle has no exit");
            }
        };
        double speed = GAME.SPEED.speedTarget();
        load(file, () -> {
            BattleState.setLoaded(e, file, false);
            GAME.SPEED.speedSet(speed); // the save's speed isn't this player's
        }, state);
    }

    /** The running battle's way out, which goes through a load unchanged. */
    public static Object exiter() {
        return get(RESOLVE, VIEW.b().state());
    }

    /**
     * {@link #capture}, for {@link #loadLocal}: a battle won or lost counts as still running, so the next step opens
     * its panel again on every PC, as no load keeps it.
     */
    public static byte[] captureLocal() {
        byte[] state = capture();
        state[CONCLUDED_AT] = 0;
        return state;
    }

    /** What the save leaves out, now. */
    public static byte[] capture() {
        BattleState battle = VIEW.b().state();
        Strategos2000 general = GAME.BATTLE_THREADS().strat;
        ByteBuffer b = ByteBuffer.allocate(1 + 8 + 1 + 1 + 8 + 4 + 8);
        b.put((byte) (battle != null ? 1 : 0));
        b.putDouble(battle != null ? getDouble(THRONE_TIMER, battle) : 0);
        b.put((byte) (battle != null && getBoolean(CONCLUDED, battle) ? 1 : 0));
        b.put((byte) (battle != null && getBoolean(DEPLOYING, battle) ? 1 : 0));
        b.putDouble(getDouble(PREV_UPDATE, general));
        b.putInt(getInt(OLD_DIVS, general));
        b.putDouble(getDouble(FLANKING, get(CONTEXT, get(OFFENSE, general))));
        return b.array();
    }

    /**
     * Restores what {@link #capture} took. A battle continues where it was, its jobs running if it is past deployment,
     * without {@code BattleState.deploy}, which would also restart the game's tick count.
     */
    private static void apply(byte[] state) {
        ByteBuffer b = ByteBuffer.wrap(state);
        boolean inBattle = b.get() != 0;
        double throneTimer = b.getDouble();
        boolean concluded = b.get() != 0;
        boolean deploying = b.get() != 0;
        BattleState battle = VIEW.b().state();
        if (inBattle != (battle != null)) {
            throw new IllegalStateException("SOSDET: the resync save was taken " + (inBattle ? "in" : "outside")
                    + " a battle, but the loaded game is " + (battle != null ? "in" : "outside") + " one");
        }
        if (battle != null) {
            set(THRONE_TIMER, battle, throneTimer);
            set(CONCLUDED, battle, concluded);
            set(DEPLOYING, battle, deploying);
            if (!deploying) {
                GAME.BATTLE_THREADS().unpause(false); // opening the battle view paused the jobs
            }
        }
        Strategos2000 general = GAME.BATTLE_THREADS().strat;
        set(PREV_UPDATE, general, b.getDouble());
        set(OLD_DIVS, general, b.getInt());
        set(FLANKING, get(CONTEXT, get(OFFENSE, general)), b.getDouble());
    }

    // ------------------------------------------------------------ reflection, resolved once

    private static Class<?> className(String name) {
        try {
            return Class.forName(name, false, GameResync.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("SOSDET: no class " + name + " in this game build" + VERSION, e);
        }
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no field " + owner.getName() + "." + name + " in this game build" + VERSION, e);
        }
    }

    private static Method method(Class<?> owner, String name, Class<?>... params) {
        try {
            Method m = owner.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no method " + owner.getName() + "." + name + " in this game build" + VERSION, e);
        }
    }

    private static Object get(Field f, Object o) {
        try {
            return f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f, e);
        }
    }

    private static double getDouble(Field f, Object o) {
        try {
            return f.getDouble(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f, e);
        }
    }

    private static int getInt(Field f, Object o) {
        try {
            return f.getInt(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f, e);
        }
    }

    private static boolean getBoolean(Field f, Object o) {
        try {
            return f.getBoolean(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f, e);
        }
    }

    private static void set(Field f, Object o, Object value) {
        try {
            f.set(o, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot write " + f, e);
        }
    }
}
