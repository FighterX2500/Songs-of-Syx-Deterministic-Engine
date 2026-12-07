package sosdet.game.cmd;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import init.constant.C;
import settlement.main.SETT;
import snake2d.util.datatypes.AREA;
import snake2d.util.datatypes.COORDINATE;
import snake2d.util.datatypes.DIR;
import snake2d.util.datatypes.RECTANGLE;
import snake2d.util.datatypes.Rec;
import snake2d.util.gui.clickable.CLICKABLE;
import snake2d.util.sets.LIST;
import sosdet.DevEntry;
import sosdet.Hooks;
import util.GUTIL;
import view.tool.PLACABLE;
import view.tool.PLACER_TYPE;
import view.tool.PlacableFixed;
import view.tool.PlacableMulti;
import view.tool.PlacableSimple;
import view.tool.PlacableSimpleTile;
import view.tool.PlacableSingle;
import world.WORLD;

/**
 * Placements with the tools the debug panels' placer entries arm (plan 0024 stage 5). In a session with developer
 * tools on, a placement by such a tool is a command ({@link DebugPlace} in a {@link DebugClick}): a world map placer's a
 * world command, applied in the world part as the human who placed; a city placer's a city command, applied where the
 * placer's city runs. It carries the tool's geometry and the placer's option buttons, which the applier sets as the
 * placer had them and puts back after, as {@code Tools.applyMulti} does with a tool's options. Each applier replays the
 * tool's own placement as vanilla's tool runs it.
 *
 * <p>The tool that places is the entry's placer, its undo (the tool swaps it in), or the second tool of a two-click
 * placer ({@code projectile}, {@code projectile mass}): their first click only notes the point and arms the second
 * tool on this PC, and the second click's command carries both points. A tool that is no debug entry's places as
 * vanilla.
 */
final class DebugPlacements {

    private static final String GAME_VERSION = " (SOSDET supports Songs of Syx V71, build 71.44)";
    /** A button's own click and its per-frame state refresh ({@code ClickableAbs}, protected): the option buttons. */
    private static final Method CLICK_A = method(CLICKABLE.ClickableAbs.class, "clickA");
    private static final Method REN_ACTION = method(CLICKABLE.ClickableAbs.class, "renAction");
    /** {@code PlacableSingle.init}, protected: the single tool's render calls it on the tile before a click. */
    private static final Method SINGLE_INIT = method(PlacableSingle.class, "init", int.class, int.class);
    /** The two-click projectile placers ({@code settlement.thing.projectiles.Test}, private): first point, second tool. */
    private static final Class<?>[] TWO_CLICK = {type("settlement.thing.projectiles.Test$Single"),
        type("settlement.thing.projectiles.Test$MASS")};
    private static final Field[] TWO_X = {field(TWO_CLICK[0], "sx"), field(TWO_CLICK[1], "sx")};
    private static final Field[] TWO_Y = {field(TWO_CLICK[0], "sy"), field(TWO_CLICK[1], "sy")};
    private static final Field[] TWO_NEXT = {field(TWO_CLICK[0], "next"), field(TWO_CLICK[1], "next")};
    /** The single tool's flood fill, as {@code PlacableSingleTool} fills. */
    private static final Object FILL_USER = new Object();

    private DebugPlacements() {
    }

    /** The debug entry a tool belongs to: its placer, its undo, or a two-click placer's second tool. */
    private record Found(DebugEntry entry, boolean undo, boolean second) {
    }

    // ---------------------------------------------------------------- hooks (this PC's player, outside the step)

    /**
     * A point tool's click ({@code drag} false) or its repeat while the button is held ({@code drag} true): a drag sends
     * a placement only when it reaches another tile than its last, one command per tile rather than per pixel.
     */
    static boolean simple(Object tool, PlacableSimple p, int x, int y, boolean drag) {
        DebugPanels d = Hooks.debugPanels();
        Found f = d == null ? null : find(d, tool, p);
        if (f == null) {
            return false;
        }
        if (!d.dragTile(x / C.TILE_SIZE, y / C.TILE_SIZE, drag)) {
            return true; // the same tile as the drag's last: vanilla places again, a session already sent it
        }
        if (f.second) {
            int i = twoClick(f.entry.placer);
            return send(d, f.entry, new DebugPlace(DebugPlace.SECOND, false, x, y, getInt(TWO_X[i], f.entry.placer),
                    getInt(TWO_Y[i], f.entry.placer), null, options(f.entry.placer)));
        }
        if (twoClick(p) >= 0) {
            return false; // the first click notes its point and arms the second tool: this PC's tool state only
        }
        return send(d, f.entry, new DebugPlace(DebugPlace.SIMPLE, f.undo, x, y, 0, 0, null, options(f.entry.placer)));
    }

    static boolean tile(Object tool, PlacableSimpleTile p, int tx, int ty) {
        DebugPanels d = Hooks.debugPanels();
        Found f = d == null ? null : find(d, tool, p);
        return f != null && send(d, f.entry, new DebugPlace(DebugPlace.TILE, f.undo, tx, ty, 0, 0, null,
                options(f.entry.placer)));
    }

    static boolean single(Object tool, PlacableSingle p, int tx, int ty) {
        DebugPanels d = Hooks.debugPanels();
        Found f = d == null ? null : find(d, tool, p);
        return f != null && send(d, f.entry, new DebugPlace(DebugPlace.SINGLE, f.undo, tx, ty, 0, 0, null,
                options(f.entry.placer)));
    }

    static boolean fixed(Object tool, PlacableFixed p, int tx, int ty) {
        DebugPanels d = Hooks.debugPanels();
        Found f = d == null ? null : find(d, tool, p);
        return f != null && send(d, f.entry, new DebugPlace(DebugPlace.FIXED, f.undo, tx, ty, p.rot(), p.size(), null,
                options(f.entry.placer)));
    }

    /** From {@code Tools.multiPlace}: a drag with an area tool a debug panel armed (sent or refused), else false. */
    static boolean multi(Object tool, PlacableMulti p, PLACER_TYPE type, AREA area) {
        DebugPanels d = Hooks.debugPanels();
        Found f = d == null ? null : find(d, tool, p);
        if (f == null) {
            return false;
        }
        RECTANGLE b = area.body();
        TileArea tiles = TileArea.of(b.x1(), b.y1(), b.width(), b.height(), area::is);
        return send(d, f.entry, new DebugPlace(DebugPlace.MULTI, f.undo, typeIndex(type), 0, 0, 0, tiles,
                options(f.entry.placer)));
    }

    /** Sends the placement, or refuses it with a notice: either way the tool doesn't place here. */
    private static boolean send(DebugPanels d, DebugEntry e, DebugPlace place) {
        sendOrRefuse(d, e, place);
        return true;
    }

    /** {@link DevEntry#SENT}, or {@link DevEntry#REFUSED} with a notice. */
    private static int sendOrRefuse(DebugPanels d, DebugEntry e, DebugPlace place) {
        int cls = DebugEntries.placeClass(e.panel(), e.key());
        String why = Debug.refusal(d, cls);
        if (why != null) {
            Debug.notice(e.key(), why);
            return DevEntry.REFUSED;
        }
        Debug.capture(cls, DebugClick.place(e.panel(), e.key(), d.nextClick(), place));
        return DevEntry.SENT;
    }

    /**
     * The entry whose panel armed {@code tool}, and which of its placers {@code p} is; null when the tool wasn't armed
     * from a panel ({@link DebugArming}): the landing view's own landing party, for one, places as vanilla.
     */
    private static Found find(DebugPanels d, Object tool, PLACABLE p) {
        int which = d.arming().which(tool, p);
        if (which == DebugArming.NONE) {
            return null;
        }
        return new Found((DebugEntry) d.arming().entry(tool), which == DebugArming.UNDO, which == DebugArming.SECOND);
    }

    /** Hook in each tool's {@code activate}: the tool takes up {@code placer}, armed from a panel or not. */
    static void activated(Object tool, PLACABLE placer) {
        DebugPanels d = Hooks.debugPanels();
        if (d != null) {
            d.arming().activated(tool, placer);
        }
    }

    /** The entry arms its tool: an activation of its placer while {@code arm} runs arms that tool. */
    static void arm(DebugPanels d, DebugEntry e, Runnable arm) {
        d.arming().begin(e, e.placer, e.placer.getUndo(), second(e.placer));
        try {
            arm.run();
        } finally {
            d.arming().end();
        }
    }

    // ---------------------------------------------------------------- the API (Engine.devPlace)

    /**
     * Places with the entry's tool over the rectangle, as a click or drag with it would: an area tool's drag over the
     * whole rectangle (the first placer type the tool takes), a point tool's click on its first tile's centre, a fixed
     * tool's on its first tile, a two-click placer's first click on the first tile and second on the last.
     */
    static int devPlace(int panel, String key, int x1, int y1, int w, int h) {
        DebugPanels d = Hooks.debugPanels();
        DebugEntry e = d.entries(panel).get(key);
        if (e == null || !e.isPlacer() || w < 1 || h < 1) {
            return DevEntry.UNKNOWN;
        }
        PLACABLE p = e.placer;
        DebugPlace place;
        String opt = options(p);
        if (twoClick(p) >= 0) {
            place = new DebugPlace(DebugPlace.SECOND, false, centre(x1 + w - 1), centre(y1 + h - 1), centre(x1),
                    centre(y1), null, opt);
        } else if (p instanceof PlacableMulti) {
            PlacableMulti m = (PlacableMulti) p;
            int type = -1;
            for (int i = 0; i < PLACER_TYPE.all.size() && type < 0; i++) {
                if (m.canBePlacedAs(PLACER_TYPE.all.get(i))) {
                    type = i;
                }
            }
            if (type < 0) {
                return DevEntry.UNKNOWN;
            }
            place = new DebugPlace(DebugPlace.MULTI, false, type, 0, 0, 0, TileArea.of(x1, y1, w, h, (x, y) -> true),
                    opt);
        } else if (p instanceof PlacableSimple) {
            place = new DebugPlace(DebugPlace.SIMPLE, false, centre(x1), centre(y1), 0, 0, null, opt);
        } else if (p instanceof PlacableSimpleTile) {
            place = new DebugPlace(DebugPlace.TILE, false, x1, y1, 0, 0, null, opt);
        } else if (p instanceof PlacableSingle) {
            place = new DebugPlace(DebugPlace.SINGLE, false, x1, y1, 0, 0, null, opt);
        } else if (p instanceof PlacableFixed) {
            PlacableFixed f = (PlacableFixed) p;
            place = new DebugPlace(DebugPlace.FIXED, false, x1, y1, f.rot(), f.size(), null, opt);
        } else {
            return DevEntry.UNKNOWN;
        }
        if (!onMap(place, panel == DebugEntries.WORLD_PANEL, w, h)) {
            return DevEntry.UNKNOWN; // the rectangle isn't on the map
        }
        return sendOrRefuse(d, e, place);
    }

    /**
     * Whether the placement's points lie on its map: the world's or the city's tiles, the city's pixels; an area's whole
     * rectangle, a fixed tool's tile. The appliers skip a placement that isn't, on every PC alike.
     */
    private static boolean onMap(DebugPlace p, boolean world, int w, int h) {
        switch (p.tool()) {
        case DebugPlace.SIMPLE:
            return pixel(p.a(), p.b(), world);
        case DebugPlace.SECOND:
            return pixel(p.a(), p.b(), world) && pixel(p.c(), p.d(), world);
        case DebugPlace.MULTI:
            return tile(p.area().x1, p.area().y1, world)
                    && tile(p.area().x1 + p.area().width - 1, p.area().y1 + p.area().height - 1, world);
        default:
            return tile(p.a(), p.b(), world) && tile(p.a() + w - 1, p.b() + h - 1, world);
        }
    }

    private static boolean tile(int tx, int ty, boolean world) {
        return world ? WORLD.IN_BOUNDS(tx, ty) : SETT.IN_BOUNDS(tx, ty);
    }

    private static boolean pixel(int x, int y, boolean world) {
        return x >= 0 && y >= 0 && tile(x / C.TILE_SIZE, y / C.TILE_SIZE, world);
    }

    private static int centre(int tile) {
        return tile * C.TILE_SIZE + C.TILE_SIZEH;
    }

    // ---------------------------------------------------------------- apply (inside the step)

    /** Replays the placement with the entry's tool, its options set as the placer had them and put back after. */
    static boolean apply(DebugEntry e, int panel, DebugPlace p) {
        PLACABLE tool = p.tool() == DebugPlace.SECOND ? second(e.placer) : p.undo() ? e.placer.getUndo() : e.placer;
        if (tool == null || !onMap(p, panel == DebugEntries.WORLD_PANEL, 1, 1)) {
            return false;
        }
        LIST<CLICKABLE> butts = e.placer.getAdditionalButt();
        String own = options(e.placer);
        if (own.length() != p.options().length()) {
            return false;
        }
        sync(butts, p.options());
        try {
            return place(e, panel, tool, p);
        } finally {
            sync(butts, own);
        }
    }

    private static boolean place(DebugEntry e, int panel, PLACABLE tool, DebugPlace p) {
        switch (p.tool()) {
        case DebugPlace.SIMPLE: {
            PlacableSimple s = (PlacableSimple) tool;
            if (s.isPlacable(p.a(), p.b()) != null) {
                return false;
            }
            s.place(p.a(), p.b());
            return true;
        }
        case DebugPlace.TILE: {
            PlacableSimpleTile s = (PlacableSimpleTile) tool;
            if (s.isPlacable(p.a(), p.b()) != null) {
                return false;
            }
            s.place(p.a(), p.b());
            return true;
        }
        case DebugPlace.SINGLE:
            return flood((PlacableSingle) tool, p.a(), p.b());
        case DebugPlace.FIXED:
            return fixedPlace((PlacableFixed) tool, p);
        case DebugPlace.MULTI:
            return multiPlace((PlacableMulti) tool, p, panel == DebugEntries.WORLD_PANEL);
        case DebugPlace.SECOND: {
            int i = twoClick(e.placer);
            int ownX = getInt(TWO_X[i], e.placer);
            int ownY = getInt(TWO_Y[i], e.placer);
            set(TWO_X[i], e.placer, p.c());
            set(TWO_Y[i], e.placer, p.d());
            try {
                PlacableSimple s = (PlacableSimple) tool;
                if (s.isPlacable(p.a(), p.b()) != null) {
                    return false;
                }
                s.place(p.a(), p.b());
                return true;
            } finally {
                set(TWO_X[i], e.placer, ownX); // this PC's own first click, as the player left it
                set(TWO_Y[i], e.placer, ownY);
            }
        }
        default:
            throw new IllegalStateException("SOSDET: a debug placement with tool " + p.tool());
        }
    }

    /** {@code PlacableSingleTool.click}, V71.44: the first tile, then the flood fill. */
    private static boolean flood(PlacableSingle s, int tx, int ty) {
        invoke(SINGLE_INIT, s, tx, ty);
        if (s.isPlacable(tx, ty) != null) {
            return false;
        }
        s.placeFirst(tx, ty);
        GUTIL.filler().init(FILL_USER);
        GUTIL.filler().fill(tx, ty);
        while (GUTIL.filler().hasMore()) {
            COORDINATE c = GUTIL.filler().poll();
            s.placeExpanded(c.x(), c.y());
            for (DIR d : DIR.ORTHO) {
                int dx = c.x() + d.x();
                int dy = c.y() + d.y();
                if (!SETT.IN_BOUNDS(dx, dy) || dx == tx && dy == ty) {
                    continue;
                }
                if (s.isPlacable(dx, dy) == null && s.expandsTo(c.x(), c.y(), dx, dy)) {
                    GUTIL.filler().fill(dx, dy);
                }
            }
        }
        GUTIL.filler().done();
        return true;
    }

    /** {@code PlacableFixedTool.click}, V71.44, with the placer's rotation and size as they were. */
    private static boolean fixedPlace(PlacableFixed f, DebugPlace p) {
        int ownRot = f.rot();
        int ownSize = f.size();
        if (p.c() < 0 || p.c() >= Math.max(1, f.rotations()) || p.d() < 0 || p.d() >= Math.max(1, f.sizes())) {
            return false;
        }
        f.rotSet(p.c());
        f.sizeSet(p.d());
        try {
            f.init(p.a(), p.b());
            int w = f.width();
            int h = f.height();
            int x1 = p.a() - w / 2;
            int y1 = p.b() - h / 2;
            if (!SETT.IN_BOUNDS(x1, y1) || !SETT.IN_BOUNDS(x1 + w - 1, y1 + h - 1) || f.placableWhole(x1, y1) != null) {
                return false;
            }
            for (int dy = 0; dy < h; dy++) {
                for (int dx = 0; dx < w; dx++) {
                    if (f.placable(x1 + dx, y1 + dy, dx, dy) != null) {
                        return false;
                    }
                }
            }
            for (int dy = 0; dy < h; dy++) {
                for (int dx = 0; dx < w; dx++) {
                    f.place(x1 + dx, y1 + dy, dx, dy);
                }
            }
            f.afterPlaced(x1, y1);
            return true;
        } finally {
            f.rotSet(ownRot);
            f.sizeSet(ownSize);
        }
    }

    /** {@code PlacableMultiTool.place}, V71.44, as {@code Tools.applyMulti} replays it, on the world's or the city's map. */
    private static boolean multiPlace(PlacableMulti m, DebugPlace p, boolean world) {
        if (p.a() < 0 || p.a() >= PLACER_TYPE.all.size()) {
            return false;
        }
        PLACER_TYPE type = PLACER_TYPE.all.get(p.a());
        AREA area = new MapArea(p.area(), world ? WORLD.TWIDTH() : SETT.TWIDTH);
        m.finishChecking(area);
        if (m.isPlacable(area, type) != null) {
            return false;
        }
        for (int y = area.body().y1(); y < area.body().y2(); y++) {
            for (int x = area.body().x1(); x < area.body().x2(); x++) {
                if (!area.is(x, y) || m.isPlacable(x, y, area, type) != null) {
                    continue;
                }
                m.place(x, y, area, type);
            }
        }
        m.finishPlacing(area);
        return true;
    }

    /** A placement's tiles as the tool's area, on a map {@code width} tiles wide. */
    private static final class MapArea implements AREA {

        private final TileArea tiles;
        private final int width;
        private final Rec body;

        MapArea(TileArea tiles, int width) {
            this.tiles = tiles;
            this.width = width;
            body = new Rec(tiles.x1, tiles.x1 + tiles.width, tiles.y1, tiles.y1 + tiles.height);
        }

        @Override
        public boolean is(int tile) {
            return is(tile % width, tile / width);
        }

        @Override
        public boolean is(int tx, int ty) {
            return tiles.is(tx, ty);
        }

        @Override
        public RECTANGLE body() {
            return body;
        }

        @Override
        public int area() {
            return tiles.count;
        }
    }

    // ---------------------------------------------------------------- the placer's options

    /** The placer's option buttons, refreshed from the placer's state: 1 selected, 0 not, - no selection. */
    static String options(PLACABLE placer) {
        LIST<CLICKABLE> butts = placer.getAdditionalButt();
        if (butts == null) {
            return "";
        }
        refresh(butts);
        StringBuilder s = new StringBuilder(butts.size());
        for (int i = 0; i < butts.size(); i++) {
            CLICKABLE b = butts.get(i);
            s.append(b instanceof CLICKABLE.ClickableAbs ? b.selectedIs() ? '1' : '0' : '-');
        }
        return s.toString();
    }

    /**
     * Clicks the option buttons until their selection is {@code want}: one at a time, refreshing them after each, so a
     * radio group (climate, ground, water depth, kill cause) and a set of toggles (resources) both end as wanted.
     */
    private static void sync(LIST<CLICKABLE> butts, String want) {
        if (butts == null) {
            return;
        }
        for (int pass = 0; pass <= butts.size(); pass++) {
            refresh(butts);
            int differs = -1;
            for (int i = 0; i < butts.size() && differs < 0; i++) {
                char c = want.charAt(i);
                if (c != '-' && butts.get(i).selectedIs() != (c == '1')) {
                    differs = i;
                }
            }
            if (differs < 0) {
                return;
            }
            invoke(CLICK_A, butts.get(differs));
        }
        refresh(butts);
        for (int i = 0; i < butts.size(); i++) {
            char c = want.charAt(i);
            if (c != '-' && butts.get(i).selectedIs() != (c == '1')) {
                throw new IllegalStateException("SOSDET: a debug placer's option button " + i + " of " + butts.size()
                        + " doesn't take the selection " + want + "; it would place with this PC's options");
            }
        }
    }

    private static void refresh(LIST<CLICKABLE> butts) {
        for (int i = 0; i < butts.size(); i++) {
            if (butts.get(i) instanceof CLICKABLE.ClickableAbs) {
                invoke(REN_ACTION, butts.get(i));
            }
        }
    }

    // ---------------------------------------------------------------- two-click placers and reflection

    /** Which two-click placer {@code p} is, or -1. */
    private static int twoClick(Object p) {
        for (int i = 0; i < TWO_CLICK.length; i++) {
            if (TWO_CLICK[i].isInstance(p)) {
                return i;
            }
        }
        return -1;
    }

    static PLACABLE second(PLACABLE first) {
        int i = twoClick(first);
        return i < 0 ? null : (PLACABLE) get(TWO_NEXT[i], first);
    }

    private static int typeIndex(PLACER_TYPE type) {
        for (int i = 0; i < PLACER_TYPE.all.size(); i++) {
            if (PLACER_TYPE.all.get(i) == type) {
                return i;
            }
        }
        throw new IllegalStateException("SOSDET: a placer type outside PLACER_TYPE.all: " + type);
    }

    private static Object get(Field f, Object o) {
        try {
            return f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f + GAME_VERSION, e);
        }
    }

    private static int getInt(Field f, Object o) {
        try {
            return f.getInt(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f + GAME_VERSION, e);
        }
    }

    private static void set(Field f, Object o, int v) {
        try {
            f.setInt(o, v);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot set " + f + GAME_VERSION, e);
        }
    }

    private static Object invoke(Method m, Object o, Object... args) {
        try {
            return m.invoke(o, args);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: cannot call " + m + GAME_VERSION, e);
        }
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name, false, DebugPlacements.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("SOSDET: no class " + name + GAME_VERSION, e);
        }
    }

    private static Field field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("SOSDET: no field " + c.getName() + "." + name + GAME_VERSION, e);
        }
    }

    private static Method method(Class<?> c, String name, Class<?>... params) {
        try {
            Method m = c.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("SOSDET: no method " + c.getName() + "." + name + GAME_VERSION, e);
        }
    }
}
