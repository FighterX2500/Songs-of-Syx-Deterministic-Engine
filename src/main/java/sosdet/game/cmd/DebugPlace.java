package sosdet.game.cmd;

import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;

/**
 * A placement with a debug panel placer's tool, as a command's arguments (plan 0024 stage 5): which tool, which of the
 * entry's placers placed (its own, or the undo the tool swapped in), where, and the placer's options. Plain Java, no game
 * classes.
 *
 * <ul>
 * <li>{@link #MULTI}: a dragged area; {@code a} the placer type, the area as a {@link TileArea}.</li>
 * <li>{@link #SIMPLE}: a pixel point ({@code a}, {@code b}).</li>
 * <li>{@link #TILE}: a tile ({@code a}, {@code b}).</li>
 * <li>{@link #SINGLE}: the start tile ({@code a}, {@code b}); every PC runs the flood fill from it.</li>
 * <li>{@link #FIXED}: the tile clicked ({@code a}, {@code b}), the rotation {@code c} and the size {@code d}.</li>
 * <li>{@link #SECOND}: a two-click placer's second click: the pixel ({@code a}, {@code b}), and its first click's pixel
 * ({@code c}, {@code d}).</li>
 * </ul>
 *
 * @param tool    the tool kind
 * @param undo    true when the tool had swapped in the entry's undo placer
 * @param a       see the tool kinds
 * @param b       see the tool kinds
 * @param c       see the tool kinds; 0 otherwise
 * @param d       see the tool kinds; 0 otherwise
 * @param area    a {@link #MULTI} placement's tiles; null otherwise
 * @param options the placer's option buttons, one character each: {@code 1} selected, {@code 0} not, {@code -} a control
 *                that holds no selection; empty for a placer with none
 */
public record DebugPlace(int tool, boolean undo, int a, int b, int c, int d, TileArea area, String options) {

    static final int MULTI = 0;
    static final int SIMPLE = 1;
    static final int TILE = 2;
    static final int SINGLE = 3;
    static final int FIXED = 4;
    static final int SECOND = 5;

    public DebugPlace {
        if (tool < MULTI || tool > SECOND) {
            throw new IllegalArgumentException("SOSDET: a debug placement with tool " + tool);
        }
        if ((tool == MULTI) != (area != null)) {
            throw new IllegalArgumentException("SOSDET: a debug placement's area goes with the area tool only");
        }
        if (options == null || !options.chars().allMatch(ch -> ch == '0' || ch == '1' || ch == '-')) {
            throw new IllegalArgumentException("SOSDET: debug placer options " + options);
        }
    }

    void write(CmdWriter w) {
        w.i(tool).b(undo).i(a).i(b).i(c).i(d).s(options);
        if (tool == MULTI) {
            area.write(w);
        }
    }

    static DebugPlace read(CmdReader r) {
        int tool = r.i();
        boolean undo = r.b();
        int a = r.i();
        int b = r.i();
        int c = r.i();
        int d = r.i();
        String options = r.s();
        TileArea area = tool == MULTI ? TileArea.read(r) : null;
        return new DebugPlace(tool, undo, a, b, c, d, area, options);
    }
}
