package sosdet.game;

import java.io.IOException;
import java.lang.reflect.Field;

import game.save.Savable;
import settlement.entity.humanoid.ai.crime.AIModule_Crime;
import settlement.entity.humanoid.ai.main.AI;
import settlement.entity.humanoid.ai.main.AIModules;
import settlement.main.SETT;
import settlement.path.components.SCOMPONENTS;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.game.cmd.DebugBook;

/**
 * The city's debug flags (plan 0024): {@code comp debug}'s ({@code SCOMPONENTS.debug}) and {@code crimes_test_toggle}'s
 * ({@code AIModule_Crime.debug}), which the city's step reads and vanilla doesn't save. Saved with the city only, ahead
 * of the settlement, so a view's load gives the viewer the owner's flags, and the viewer's own city's load at the
 * view's end gives it back its own; a world load keeps them. A save without it (any one before) leaves them as the
 * game made them.
 */
public final class GameDebugCity extends Savable {

    static final String KEY = "SOSDET_DEBUG_CITY";
    private static final String VERSION = " (SOSDET supports Songs of Syx V71, build 71.44)";
    private static final Field COMP_DEBUG = field(SCOMPONENTS.class, "debug");
    private static final Field CRIMINAL = field(AIModules.class, "criminal");
    private static final Field CRIME_DEBUG = field(AIModule_Crime.class, "debug");

    GameDebugCity() {
        super(KEY);
    }

    @Override
    protected void save(FilePutter file) {
        byte[] v = DebugBook.cityBytes(get(COMP_DEBUG, SETT.PATH().comps), get(CRIME_DEBUG, crime()));
        file.i(v.length);
        file.bs(v);
    }

    @Override
    protected void load(FileGetter file) throws IOException {
        int n = file.i();
        if (n < 0 || n > 64) {
            throw new IOException("SOSDET: city debug flags of " + n + " bytes");
        }
        byte[] v = new byte[n];
        file.bs(v);
        boolean[] flags = DebugBook.cityFromBytes(v);
        set(COMP_DEBUG, SETT.PATH().comps, flags[0]);
        set(CRIME_DEBUG, crime(), flags[1]);
    }

    private static Object crime() {
        try {
            return CRIMINAL.get(AI.modules());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read AIModules.criminal" + VERSION, e);
        }
    }

    private static boolean get(Field f, Object o) {
        try {
            return f.getBoolean(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f + VERSION, e);
        }
    }

    private static void set(Field f, Object o, boolean v) {
        try {
            f.setBoolean(o, v);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot set " + f + VERSION, e);
        }
    }

    private static Field field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("SOSDET: no field " + c.getName() + "." + name + VERSION, e);
        }
    }
}
