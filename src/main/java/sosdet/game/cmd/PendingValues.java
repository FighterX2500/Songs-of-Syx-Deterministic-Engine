package sosdet.game.cmd;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * This PC's edits of commanded settings (docs/commands.md, "Settings"): the overlay a setting's input shows until its
 * command applies, and the coalescing that sends a run of edits as few commands. A setting command is its target (the
 * command id and what it sets, {@link #key}) followed by its value, an int, last.
 *
 * <ul>
 * <li>{@link #edit}: the player set a value. It waits, so a drag or typed digits go as their latest value only: it is
 * sent once the input has been still for {@link #QUIET_NANOS}, or after {@link #MAX_HOLD_NANOS} of edits.</li>
 * <li>{@link #shown}: what the input shows: the latest edit until every command this PC sent for the target has
 * reached its step (applied or skipped, on every PC alike), then the game's own value again.</li>
 * <li>{@link #due}: the commands to send now.</li>
 * </ul>
 *
 * UI state only: the step never reads it, so it can't change the simulation; it only removes entries as this PC's
 * commands reach their step ({@link #reached}). An entry sent and never reached (dropped by a resync or a watch-only
 * PC) goes stale after steps ran, never in a pause, where nothing applies. Plain Java, no game classes.
 */
public final class PendingValues {

    /** An input still for this long is done: its value is sent. Below a typist's gap between digits, mostly. */
    static final long QUIET_NANOS = 250_000_000L;
    /** A value held back no longer than this while the input keeps changing (a long drag). */
    static final long MAX_HOLD_NANOS = 500_000_000L;
    /** Steps after a send before a command that never reached its step may go stale, given {@link #STALE_NANOS}. */
    static final long STALE_MIN_STEPS = 120;
    /** Real time after a send before such a command goes stale, once {@link #STALE_MIN_STEPS} ran. */
    static final long STALE_NANOS = 3_000_000_000L;
    /** Steps after which such a command is stale at any time: past any delay the log stamps with (twice its most). */
    static final long STALE_STEPS = 2 * sosdet.ai.AiLog.MAX_DELAY_STEPS;
    /** {@link #edit}'s {@code current} when the hook can't read the game's value: the first edit is always sent. */
    static final int UNKNOWN = Integer.MIN_VALUE;

    private static final class Entry {
        final byte[] key;
        /** The latest edit: what the input shows. */
        int value;
        /** {@link #value} is not sent yet. */
        boolean unsent;
        /** The last value sent. */
        int sent;
        /** Commands sent for this key that haven't reached their step. */
        int inFlight;
        long editedAt;
        long heldSince;
        long sentStep;
        long sentAt;

        Entry(byte[] key) {
            this.key = key;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    /** The player set {@code key}'s setting to {@code value}; {@code current} is the game's value now, or {@link #UNKNOWN}. */
    synchronized void edit(byte[] key, int value, int current, long nanos) {
        Entry e = find(key);
        if (e == null) {
            if (value == current) {
                return; // nothing to change, nothing on its way
            }
            e = new Entry(key.clone());
            entries.add(e);
        } else if (e.value == value) {
            return; // the same edit again (a held slider, a repeating button): nothing new
        } else if (e.unsent && e.inFlight == 0 && value == current) {
            entries.remove(e); // back where the game is before anything was sent
            return;
        } else if (e.unsent && e.inFlight > 0 && value == e.sent) {
            e.value = value; // back to the value already on its way: nothing more to send
            e.unsent = false;
            return;
        }
        // Otherwise a new value, sent in its turn: even back to the game's value while another is on its way, or the
        // one on its way would win.
        if (!e.unsent) {
            e.unsent = true;
            e.heldSince = nanos;
        }
        e.value = value;
        e.editedAt = nanos;
    }

    /** What {@code key}'s input shows: this PC's latest edit while one is waiting or on its way, else {@code actual}. */
    synchronized int shown(byte[] key, int actual, long step, long nanos) {
        Entry e = find(key);
        if (e == null) {
            return actual;
        }
        if (stale(e, step, nanos)) {
            entries.remove(e);
            return actual;
        }
        return e.value;
    }

    /** Nothing waits or is on its way: every input shows the game's value. */
    synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * The commands to send now, each its key and value, oldest edit first: every waiting value whose input is done
     * ({@link #QUIET_NANOS}) or held long enough ({@link #MAX_HOLD_NANOS}), or all waiting values with {@code all}
     * (another command goes out after them, in the order the player acted). Counts each as sent at {@code step}.
     */
    synchronized List<byte[]> due(long step, long nanos, boolean all) {
        List<byte[]> out = null;
        for (Entry e : entries) {
            if (!e.unsent || !(all || nanos - e.editedAt >= QUIET_NANOS || nanos - e.heldSince >= MAX_HOLD_NANOS)) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<>();
            }
            out.add(ByteBuffer.allocate(e.key.length + 4).put(e.key).putInt(e.value).array());
            e.unsent = false;
            e.sent = e.value;
            e.inFlight++;
            e.sentStep = step;
            e.sentAt = nanos;
        }
        return out == null ? List.of() : out;
    }

    /**
     * A command of this PC's reached its step (applied, or skipped on every PC alike). If it is a setting with an entry,
     * one fewer of that key's commands is on its way; with none left and nothing waiting, the input shows the game's
     * value again. No allocation: called inside the step.
     */
    synchronized void reached(byte[] payload) {
        if (entries.isEmpty()) {
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            int n = e.key.length;
            if (payload.length == n + 4 && Arrays.equals(payload, 0, n, e.key, 0, n)) {
                if (e.inFlight > 0) {
                    e.inFlight--;
                }
                if (e.inFlight == 0 && !e.unsent) {
                    entries.remove(i);
                }
                return;
            }
        }
    }

    /** A load (a resync too): what was on its way is gone or loaded; every input shows the game's value. */
    public synchronized void clear() {
        entries.clear();
    }

    private static boolean stale(Entry e, long step, long nanos) {
        if (e.unsent || e.inFlight == 0) {
            return false;
        }
        long steps = step - e.sentStep;
        return steps > STALE_STEPS || (steps > STALE_MIN_STEPS && nanos - e.sentAt > STALE_NANOS);
    }

    private Entry find(byte[] key) {
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (Arrays.equals(e.key, key)) {
                return e;
            }
        }
        return null;
    }
}
