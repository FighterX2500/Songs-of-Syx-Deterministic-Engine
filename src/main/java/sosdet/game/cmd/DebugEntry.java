package sosdet.game.cmd;

import snake2d.util.gui.clickable.CLICKABLE;
import snake2d.util.misc.ACTION;
import util.data.BOOLEAN.BOOLEAN_MUTABLE;
import view.tool.PLACABLE;

/**
 * One entry of a developer debug panel (plan 0024): the button's click action, set by the panel's {@code get} (patch
 * 93-debug-panels). It holds what vanilla's button did (the entry's action, or its checkbox and toggle) and, once the
 * panel is built, its panel and key. A click runs {@link Debug#click}, which runs the entry as vanilla, sends it as a
 * command, or refuses it.
 */
public final class DebugEntry implements ACTION {

    /** The entry's action; a placer's arms its tool. Null for a toggle. */
    final ACTION action;
    /** A toggle's value, and its checkbox, which holds the value clicked. Null for an action. */
    final BOOLEAN_MUTABLE toggle;
    final CLICKABLE box;
    /** The tool a placer arms; null for any other entry. */
    final PLACABLE placer;
    private int panel = -1;
    private String key;

    private DebugEntry(ACTION action, BOOLEAN_MUTABLE toggle, CLICKABLE box, PLACABLE placer) {
        this.action = action;
        this.toggle = toggle;
        this.box = box;
        this.placer = placer;
    }

    static DebugEntry action(ACTION action) {
        if (action instanceof Placer) {
            Placer p = (Placer) action;
            return new DebugEntry(p.arm, null, null, p.tool);
        }
        return new DebugEntry(action, null, null, null);
    }

    static DebugEntry toggle(CLICKABLE box, BOOLEAN_MUTABLE toggle) {
        return new DebugEntry(null, toggle, box, null);
    }

    /** The click (the button's click action, after its own {@code clickA}). */
    @Override
    public void exe() {
        Debug.click(this, toggle != null && box.selectedIs());
    }

    /** Vanilla's click: the action, or the toggle set to the checkbox's new value. */
    void run(boolean value) {
        if (toggle != null) {
            toggle.set(value);
        } else {
            action.exe();
        }
    }

    boolean isToggle() {
        return toggle != null;
    }

    boolean isPlacer() {
        return placer != null;
    }

    /** Set when the panel is built, from its map. */
    void keyed(int panel, String key) {
        this.panel = panel;
        this.key = key;
    }

    /** The panel, or -1 before the panel was built. */
    int panel() {
        return panel;
    }

    /** The key in the panel's map, or null before the panel was built. */
    String key() {
        return key;
    }

    /** A placer's arming action, marked with its tool (the panels' {@code add(PLACABLE)} overloads). */
    static final class Placer implements ACTION {
        final PLACABLE tool;
        final ACTION arm;

        Placer(PLACABLE tool, ACTION arm) {
            this.tool = tool;
            this.arm = arm;
        }

        @Override
        public void exe() {
            arm.exe();
        }
    }
}
