package sosdet.ext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sosdet.ai.CmdReader;
import sosdet.hash.HashLog;

/**
 * What the mods registered ({@link Mods}), and the engine's side of it: plain Java, no game. One per game process:
 * configuration that lives as long as the process, like the engine's own command tables, never a session's state. New
 * keys come while the mods' jars are scanned, until the first game is made ({@link #close}); from then on the layout is
 * fixed, in key order, so nothing depends on the order the mods registered in. A script constructed again may register
 * its keys again with the same shape; its newest objects replace the old.
 *
 * <p>Engine use only: a mod registers through {@link Mods}.
 */
public final class ModRegistry {

    /** The engine's command id of every mod city command: the payload holds the key, then the mod's arguments. */
    public static final int CITY_COMMAND = 9200;
    /** The engine's command id of every mod world command. */
    public static final int WORLD_COMMAND = 9201;
    /**
     * A mod command's number in the applied log ({@code Applied.command}): this plus its place in key order on this
     * PC, named by {@code Engine.commandName}.
     */
    public static final int LOG_ID_BASE = 0x10000;
    /** The most values a report-values block or a crossing holds. */
    public static final int MAX_SIZE = 1024;
    /** The most a crossing counter reaches: a report carries it as a whole double. */
    public static final long MAX_TOTAL = (1L << 52) - 1;
    /** The world save's section of the totals the world applied (each human's), with any crossing registered. */
    public static final String APPLIED_KEY = "SOSDET_MOD_APPLIED";
    /** The city save's section of the totals its city sent, with any crossing registered. */
    public static final String SENT_KEY = "SOSDET_MOD_SENT";

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+");
    private static final int KEY_MAX = 64;

    private final Map<String, Object> byKey = new HashMap<>();
    private boolean closed;
    // in key order, once closed
    private ModCommand[] commands = new ModCommand[0];
    private byte[][] commandKeys = new byte[0][];
    private Section[] sections = new Section[0];
    private ModReportValues[] values = new ModReportValues[0];
    private ModCrossing[] crossings = new ModCrossing[0];
    private int reportSize;
    private long fingerprint;

    // ------------------------------------------------------------ registration (Mods)

    /*
     * The game may construct a mod's script more than once in a process (a scan of the mods' jars makes new script
     * objects, and a scan can run as a game is made). Registering a key again with the same kind and size therefore
     * replaces the applier, source or section object and returns the same handle: the newest wins. Another kind or
     * size for a key fails, and so does a new key once the first game was made.
     */

    ModCommand command(String key, boolean world, ModCommand.Applier applier) {
        Object o = existing(key);
        if (o == null) {
            ModCommand c = new ModCommand(newKey(key), world, applier);
            byKey.put(key, c);
            return c;
        }
        if (!(o instanceof ModCommand) || ((ModCommand) o).world() != world) {
            throw changed(key, o, world ? "a world command" : "a city command");
        }
        ModCommand c = (ModCommand) o;
        c.replace(applier);
        return c;
    }

    void section(String key, ModSection section) {
        if (section == null) {
            throw new IllegalArgumentException("SOSDET: section " + key + " is null");
        }
        Object o = existing(key);
        if (o == null) {
            byKey.put(newKey(key), new Section(key, section));
            return;
        }
        if (!(o instanceof Section)) {
            throw changed(key, o, "a section");
        }
        ((Section) o).section = section;
    }

    ModReportValues reportValues(String key, int size, ModReportValues.Source source) {
        Object o = existing(key);
        if (o == null) {
            ModReportValues v = new ModReportValues(newKey(key), size, source);
            byKey.put(key, v);
            return v;
        }
        if (!(o instanceof ModReportValues) || ((ModReportValues) o).size() != size) {
            throw changed(key, o, "report values of size " + size);
        }
        ModReportValues v = (ModReportValues) o;
        v.replace(source);
        return v;
    }

    ModCrossing crossing(String key, int size, ModCrossing.Applier applier) {
        Object o = existing(key);
        if (o == null) {
            ModCrossing c = new ModCrossing(newKey(key), size, applier);
            byKey.put(key, c);
            return c;
        }
        if (!(o instanceof ModCrossing) || ((ModCrossing) o).size() != size) {
            throw changed(key, o, "a crossing of size " + size);
        }
        ModCrossing c = (ModCrossing) o;
        c.replace(applier);
        return c;
    }

    boolean registered(String key) {
        return byKey.containsKey(key);
    }

    /** What {@code key} is registered as, or null; fails on a malformed key. */
    private Object existing(String key) {
        if (key == null || key.length() > KEY_MAX || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("SOSDET: mod key '" + key + "': the mod's name and the thing's name joined"
                    + " by a dot, letters, digits, '_' and '-', at most " + KEY_MAX + " characters");
        }
        return byKey.get(key);
    }

    private String newKey(String key) {
        if (closed) {
            throw new IllegalStateException("SOSDET: " + key + " registered after the first game was made; register from"
                    + " your script's constructor");
        }
        return key;
    }

    private static IllegalArgumentException changed(String key, Object was, String now) {
        return new IllegalArgumentException("SOSDET: mod key " + key + " is registered already as " + was
                + ", not as " + now);
    }

    /** A mod's section, by key. */
    private static final class Section {
        final String key;
        /** The mod's object; a script constructed again replaces it. */
        ModSection section;

        Section(String key, ModSection section) {
            this.key = key;
            this.section = section;
        }

        @Override
        public String toString() {
            return "mod section " + key;
        }
    }

    // ------------------------------------------------------------ closing

    /**
     * Ends registration and lays everything out in key order: report values first, then the crossings' totals. The
     * engine calls it when it makes the first game; again does nothing.
     */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        List<String> keys = new ArrayList<>(byKey.keySet());
        keys.sort(Comparator.naturalOrder());
        List<ModCommand> cs = new ArrayList<>();
        List<Section> ss = new ArrayList<>();
        List<ModReportValues> vs = new ArrayList<>();
        List<ModCrossing> xs = new ArrayList<>();
        for (String k : keys) {
            Object o = byKey.get(k);
            if (o instanceof ModCommand) {
                cs.add((ModCommand) o);
            } else if (o instanceof Section) {
                ss.add((Section) o);
            } else if (o instanceof ModReportValues) {
                vs.add((ModReportValues) o);
            } else {
                xs.add((ModCrossing) o);
            }
        }
        commands = cs.toArray(new ModCommand[0]);
        commandKeys = new byte[commands.length][];
        for (int i = 0; i < commands.length; i++) {
            commandKeys[i] = commands[i].key().getBytes(StandardCharsets.UTF_8);
        }
        sections = ss.toArray(new Section[0]);
        values = vs.toArray(new ModReportValues[0]);
        crossings = xs.toArray(new ModCrossing[0]);
        long h = HashLog.start();
        int at = 0;
        for (ModReportValues v : values) {
            v.offset = at;
            at += v.size();
            h = mixKey(h, 'v', v.key(), v.size());
        }
        for (int i = 0; i < crossings.length; i++) {
            crossings[i].offset = at;
            crossings[i].place = i;
            at += crossings[i].size();
            h = mixKey(h, 'x', crossings[i].key(), crossings[i].size());
        }
        reportSize = at;
        fingerprint = at == 0 ? 0 : h;
    }

    private static long mixKey(long h, char kind, String key, int size) {
        byte[] b = key.getBytes(StandardCharsets.UTF_8);
        return HashLog.mix(HashLog.mix(HashLog.mix(h, kind), b, 0, b.length), size);
    }

    public boolean closed() {
        return closed;
    }

    private void requireClosed() {
        if (!closed) {
            throw new IllegalStateException("SOSDET: the mods' registry is read only once the first game is made");
        }
    }

    // ------------------------------------------------------------ commands

    /** True for the engine's ids of mod commands. */
    public static boolean modCommand(int id) {
        return id == CITY_COMMAND || id == WORLD_COMMAND;
    }

    /**
     * Applies a mod command's payload inside the step: the key, then its applier on the arguments. False when the
     * applier skipped it (its target gone, on every PC alike). An unknown key, or one of the other part, fails as an
     * unknown command id does: the PCs don't run the same mods.
     */
    public boolean apply(CmdReader r) {
        requireClosed();
        String key = r.s();
        Object o = byKey.get(key);
        if (!(o instanceof ModCommand)) {
            throw new IllegalStateException("SOSDET: unknown mod command " + key + " (another mod or mod version?)");
        }
        ModCommand c = (ModCommand) o;
        if (c.world() != (r.id() == WORLD_COMMAND)) {
            throw new IllegalStateException("SOSDET: mod command " + key + " came as a " + (c.world() ? "city" : "world")
                    + " command (another mod version?)");
        }
        return c.apply(r);
    }

    /**
     * A mod command's number for the applied log ({@link #LOG_ID_BASE} plus its place), or {@code id} itself when its
     * key isn't registered here. Reads the key's bytes in place: no allocation (it runs in the step).
     */
    public int logId(int id, byte[] payload) {
        if (payload.length < 6) {
            return id;
        }
        int n = (payload[2] & 0xFF) << 24 | (payload[3] & 0xFF) << 16 | (payload[4] & 0xFF) << 8 | payload[5] & 0xFF;
        for (int k = 0; k < commandKeys.length; k++) {
            byte[] key = commandKeys[k];
            if (key.length == n && payload.length >= 6 + n && Arrays.equals(payload, 6, 6 + n, key, 0, n)) {
                return LOG_ID_BASE + k;
            }
        }
        return id;
    }

    /** The name of a mod command's log number ({@link #logId}), or null for any other number. */
    public String logName(int logId) {
        int k = logId - LOG_ID_BASE;
        if (k >= 0 && k < commands.length) {
            return commands[k].toString();
        }
        if (logId == CITY_COMMAND) {
            return "mod city command";
        }
        return logId == WORLD_COMMAND ? "mod world command" : null;
    }

    // ------------------------------------------------------------ sections

    public int sections() {
        return sections.length;
    }

    public String sectionKey(int k) {
        return sections[k].key;
    }

    /** The mod's newest object for the section at {@code k} in key order. */
    public ModSection section(int k) {
        return sections[k].section;
    }

    /** True for a world save section the mods add: a mod's section, or the applied crossing totals. */
    public boolean worldKey(String key) {
        if (APPLIED_KEY.equals(key)) {
            return crossings.length > 0;
        }
        return byKey.get(key) instanceof Section;
    }

    /** Every section reset: a new game, or a load about to replace them. */
    public void resetSections() {
        for (Section s : sections) {
            s.section.reset();
        }
    }

    /** Mixes every mod section into {@code h}, in key order; with none, {@code h}. No allocation. */
    public long hashSections(long h) {
        for (Section s : sections) {
            h = s.section.hash(h);
        }
        return h;
    }

    // ------------------------------------------------------------ the city report

    /** The mod values each city report carries: every report-values block, then every crossing's totals. */
    public int reportSize() {
        return reportSize;
    }

    /** What the report's mod values are laid out by, the same on every PC that runs the same mods; 0 for none. */
    public long fingerprint() {
        return fingerprint;
    }

    /**
     * Fills {@code out} ({@link #reportSize}) for a city report: each block from its source, then the crossings' totals
     * this city sent ({@code sent}'s row 0; null only with no crossing).
     */
    public void fillReport(double[] out, CrossingBook sent) {
        requireClosed();
        for (ModReportValues v : values) {
            double[] block = new double[v.size()];
            v.source().fill(block);
            System.arraycopy(block, 0, out, v.offset, block.length);
        }
        for (ModCrossing c : crossings) {
            for (int i = 0; i < c.size(); i++) {
                out[c.offset + i] = sent.get(0, c.place, i);
            }
        }
    }

    public ModCrossing[] crossings() {
        requireClosed();
        return crossings.clone();
    }

    /**
     * A city sends {@code amount} of counter {@code i} of {@code c}: into its totals ({@code sent}'s row 0). With
     * {@code applied} (no session) the world takes it at once for the human {@code slot}: its total moves with the
     * city's, and the applier runs.
     */
    public void send(ModCrossing c, int i, long amount, CrossingBook sent, CrossingBook applied, int slot) {
        requireClosed();
        sent.add(0, c.place, i, amount);
        if (applied != null) {
            applied.add(slot, c.place, i, amount);
            c.applier().apply(slot, i, amount);
        }
    }

    /**
     * A city report of the human in {@code slot} applies in the world part: each crossing counter whose total in it
     * ({@code mods}) passed what the world applied ({@code applied}'s row {@code slot}) goes to its applier, by the
     * difference, and the world's total moves up to it. A total at or below the world's (a report seen again, a city
     * loaded from older than the world) changes nothing. No allocation.
     */
    public void applyReport(int slot, double[] mods, CrossingBook applied) {
        for (ModCrossing c : crossings) {
            for (int i = 0; i < c.size(); i++) {
                long total = (long) mods[c.offset + i];
                long done = applied.get(slot, c.place, i);
                if (total > done) {
                    applied.set(slot, c.place, i, total);
                    c.applier().apply(slot, i, total - done);
                }
            }
        }
    }
}
