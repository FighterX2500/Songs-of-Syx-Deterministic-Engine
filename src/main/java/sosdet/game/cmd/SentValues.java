package sosdet.game.cmd;

import java.util.HashMap;
import java.util.Map;

/**
 * This PC's value commands not yet applied, so a slider dragged or held sends a value once instead of once a frame
 * (the trade settings, SOSGSGMP co-op). UI state only, never the simulation's: an entry goes when its command applies
 * or after {@link #STALE_NANOS}, so a command a resync dropped can't hold a value back. Plain Java, no game classes.
 */
final class SentValues {

    /** After this long an unapplied value no longer counts as on its way (the log's round trip is well under it). */
    static final long STALE_NANOS = 3_000_000_000L;

    private static final class Sent {
        final int value;
        final long at;

        Sent(int value, long at) {
            this.value = value;
            this.at = at;
        }
    }

    private final Map<Long, Sent> pending = new HashMap<>();

    static long key(int id, int index) {
        return ((long) id << 32) | (index & 0xFFFF_FFFFL);
    }

    /**
     * True when {@code value} must be sent for {@code key}: it differs from the value on its way, or, with none on its
     * way, from {@code now}, the game's current value. A true answer counts the value as sent at {@code nanos}.
     */
    synchronized boolean send(long key, int value, int now, long nanos) {
        Sent s = pending.get(key);
        if (s != null && nanos - s.at > STALE_NANOS) {
            pending.remove(key);
            s = null;
        }
        if (s != null ? s.value == value : now == value) {
            return false;
        }
        pending.put(key, new Sent(value, nanos));
        return true;
    }

    /** A command for {@code key} applied with {@code value} (on every PC): it is no longer on its way here. */
    synchronized void applied(long key, int value) {
        Sent s = pending.get(key);
        if (s != null && s.value == value) {
            pending.remove(key);
        }
    }

    synchronized void clear() {
        pending.clear();
    }
}
