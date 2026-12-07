package sosdet.game.cmd;

import java.util.ArrayList;
import java.util.List;

/**
 * Which placement tools a debug panel entry armed (plan 0024), by the tool object that places: a debug placement is one
 * made with a tool the panel armed, never one whose placer is merely the same object. The city panel's
 * {@code complex: landing party} is the landing view's own placer, and the landing must place as vanilla. Plain Java:
 * tools, entries and placers are compared by identity only.
 *
 * <p>A tool is armed when it is activated with the entry's placer while that entry arms it ({@link #begin}). It stays
 * armed while it swaps to the entry's undo or its two-click second tool and back; any other activation of it, the
 * entry's own placer included, ends it.
 */
final class DebugArming {

    /** Which of the entry's placers a tool holds: its own, its undo, a two-click placer's second tool. */
    static final int PLACER = 0;
    static final int UNDO = 1;
    static final int SECOND = 2;
    static final int NONE = -1;

    /** The entry arming now, its placer, undo and second tool; null when no entry arms. */
    private Object[] begun;
    /** True from a fresh arming of a tool ({@code ToolPlacer.activate}) to the activation it makes. */
    private boolean fresh;
    /** Per armed tool: the tool, the entry, its placer, undo and second tool, and what the tool holds now. */
    private final List<Object[]> slots = new ArrayList<>();

    /** The entry starts arming its tool: an activation of its placer from now to {@link #end} arms that tool. */
    void begin(Object entry, Object placer, Object undo, Object second) {
        begun = new Object[] {entry, placer, undo, second};
    }

    void end() {
        begun = null;
    }

    /**
     * A tool manager arms a placer afresh, after its tool was put away or to replace it (not a swap to the undo or the
     * second tool, which activate the tool directly): the activation that follows keeps no earlier arming.
     */
    void fresh() {
        fresh = true;
    }

    /** The placement tool {@code tool} was activated with {@code placer}. */
    void activated(Object tool, Object placer) {
        boolean afresh = fresh;
        fresh = false;
        Object[] s = slot(tool);
        if (begun != null && placer == begun[1]) {
            if (s != null) {
                slots.remove(s);
            }
            slots.add(new Object[] {tool, begun[0], begun[1], begun[2], begun[3], placer});
            return;
        }
        if (afresh) {
            if (s != null) {
                slots.remove(s); // armed afresh, not from a panel: whatever the tool held before is gone
            }
            return;
        }
        if (s == null) {
            // the undo or the second tool may be another kind of tool than the placer's: it joins its entry's arming
            for (Object[] o : slots) {
                if (placer != null && (placer == o[3] || placer == o[4])) {
                    slots.add(new Object[] {tool, o[1], o[2], o[3], o[4], placer});
                    hold(o[1], placer);
                    return;
                }
            }
            return;
        }
        boolean swapBack = placer == s[2] && s[5] != s[2]; // from the undo or the second tool back to the placer
        if (swapBack || placer != null && (placer == s[3] || placer == s[4])) {
            hold(s[1], placer);
            return;
        }
        slots.remove(s);
    }

    /** Every tool the entry armed now holds {@code placer}: one ToolPlacer swaps among them. */
    private void hold(Object entry, Object placer) {
        for (Object[] o : slots) {
            if (o[1] == entry) {
                o[5] = placer;
            }
        }
    }

    /** What {@code tool} holds of its entry when it places with {@code placer}: {@link #PLACER} and the others. */
    int which(Object tool, Object placer) {
        Object[] s = slot(tool);
        if (s == null || placer == null) {
            return NONE;
        }
        return placer == s[2] ? PLACER : placer == s[3] ? UNDO : placer == s[4] ? SECOND : NONE;
    }

    /** The entry that armed {@code tool}, or null. */
    Object entry(Object tool) {
        Object[] s = slot(tool);
        return s == null ? null : s[1];
    }

    /** A new game: its tools are new. */
    void clear() {
        begun = null;
        fresh = false;
        slots.clear();
    }

    private Object[] slot(Object tool) {
        for (Object[] s : slots) {
            if (s[0] == tool) {
                return s;
            }
        }
        return null;
    }
}
