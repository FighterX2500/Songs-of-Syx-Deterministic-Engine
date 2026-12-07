package sosdet.game.cmd;

import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;

/**
 * One click in a developer debug panel as a command's arguments (plan 0024), and their codec. Plain Java, no game
 * classes. Every debug command carries, after its id: the panel, the entry's key, this PC's click counter (so a second
 * click on the same entry isn't dropped as a repeat before the first applies) and what was done:
 * <ul>
 * <li>{@link #PRESS}: the entry's action, nothing more;</li>
 * <li>{@link #TOGGLE}: the checkbox's new value;</li>
 * <li>{@link #FOLLOW_UP}: a control inside the popup the entry opens: the control's name, a text and two numbers (the
 * event engine's Expire; an event forced by its key and index; a weather or light slider by its index and value).</li>
 * <li>{@link #PLACE}: a placement with the tool the entry armed, a {@link DebugPlace}.</li>
 * </ul>
 *
 * @param panel   {@link DebugEntries#GENERAL}, {@link DebugEntries#WORLD_PANEL} or {@link DebugEntries#CITY_PANEL}
 * @param key     the entry's key in the panel's map
 * @param click   this PC's click counter; 0 for a slider, whose repeats of one value may well be dropped
 * @param kind    {@link #PRESS}, {@link #TOGGLE} or {@link #FOLLOW_UP}
 * @param value   a toggle's new value; false otherwise
 * @param control a follow-up's control; "" otherwise
 * @param text    a follow-up's text; "" otherwise
 * @param a       a follow-up's first number; 0 otherwise
 * @param b       a follow-up's second number; 0 otherwise
 * @param place   a placement; null otherwise
 */
public record DebugClick(int panel, String key, int click, int kind, boolean value, String control, String text, int a,
        int b, DebugPlace place) {

    public static final int PRESS = 0;
    public static final int TOGGLE = 1;
    public static final int FOLLOW_UP = 2;
    public static final int PLACE = 3;

    public DebugClick {
        if (panel < 0 || panel >= DebugEntries.PANELS) {
            throw new IllegalArgumentException("SOSDET: a debug click on panel " + panel);
        }
        if (key == null || control == null || text == null) {
            throw new IllegalArgumentException("SOSDET: a debug click with a null key, control or text");
        }
        if (kind < PRESS || kind > PLACE) {
            throw new IllegalArgumentException("SOSDET: a debug click of kind " + kind);
        }
        if ((kind == PLACE) != (place != null)) {
            throw new IllegalArgumentException("SOSDET: a debug click's placement goes with kind " + PLACE + " only");
        }
    }

    static DebugClick press(int panel, String key, int click) {
        return new DebugClick(panel, key, click, PRESS, false, "", "", 0, 0, null);
    }

    static DebugClick toggle(int panel, String key, int click, boolean value) {
        return new DebugClick(panel, key, click, TOGGLE, value, "", "", 0, 0, null);
    }

    static DebugClick followUp(int panel, String key, int click, String control, String text, int a, int b) {
        return new DebugClick(panel, key, click, FOLLOW_UP, false, control, text, a, b, null);
    }

    static DebugClick place(int panel, String key, int click, DebugPlace place) {
        return new DebugClick(panel, key, click, PLACE, false, "", "", 0, 0, place);
    }

    /** Writes the arguments after the command's id. */
    CmdWriter write(CmdWriter w) {
        w.i(panel).s(key).i(click).i(kind);
        if (kind == TOGGLE) {
            w.b(value);
        } else if (kind == FOLLOW_UP) {
            w.s(control).s(text).i(a).i(b);
        } else if (kind == PLACE) {
            place.write(w);
        }
        return w;
    }

    /** Reads the arguments {@link #write} wrote, after the command's id. */
    static DebugClick read(CmdReader r) {
        int panel = r.i();
        String key = r.s();
        int click = r.i();
        int kind = r.i();
        if (kind == TOGGLE) {
            return toggle(panel, key, click, r.b());
        }
        if (kind == FOLLOW_UP) {
            return followUp(panel, key, click, r.s(), r.s(), r.i(), r.i());
        }
        if (kind == PLACE) {
            return place(panel, key, click, DebugPlace.read(r));
        }
        if (kind != PRESS) {
            throw new IllegalStateException("SOSDET: a debug command of kind " + kind + " (another engine version?)");
        }
        return press(panel, key, click);
    }
}
