package sosdet.game.cmd;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import game.GAME;
import game.event.engine.EVENT_HANDLER;
import game.boosting.BSourceInfo;
import game.boosting.BValue;
import game.boosting.Boostable;
import game.event.engine.Event;
import game.time.Light;
import game.time.TIME;
import settlement.main.SETT;
import settlement.weather.WeatherThing;
import snake2d.util.gui.clickable.CLICKABLE;
import snake2d.util.misc.ACTION;
import snake2d.util.sets.LIST;
import sosdet.DevEntry;
import sosdet.Hooks;
import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;
import util.data.BOOLEAN.BOOLEAN_MUTABLE;
import util.data.INT;
import view.main.VIEW;
import view.sett.IDebugPanelSett;
import view.tool.PLACABLE;
import view.tool.PlacableFixed;
import view.tool.PlacableSimple;
import view.tool.PlacableSimpleTile;
import view.tool.PlacableSingle;
import view.world.panel.IDebugPanelWorld;

/**
 * The game's developer debug panels in a session (plan 0024), ids 9100-9199. A click on an entry runs it as vanilla
 * without a session. In one, with developer tools on ({@code Engine.devTools}), it goes by the entry's class
 * ({@link DebugEntries}): a WORLD entry is a command applied in the world part on every PC, as the human who clicked; a
 * CITY entry a command applied at the step's start where the clicker's city runs; a LOCAL entry or a placer's arming
 * runs at once. Refused with a notice: an OFF entry, any entry with developer tools off, and a command while this PC
 * only watches (a viewer stays watch-only, decision D4) or can't send one. The popup controls of three entries are
 * commands too: the event engine's Expire and its forcing of an event, the weather's sliders and the light test's
 * slider; so is a placement with the tool a placer entry armed ({@link DebugPlacements}).
 *
 * <p>9100 is a world command, 9101 a city one; both carry a {@link DebugClick}. The applier finds the entry by panel
 * and key in the panels as this PC's game last built them, re-checks its class, and runs what vanilla's button ran.
 */
public final class Debug {

    static final int WORLD_ID = 9100;
    static final int CITY_ID = 9101;

    private static final String GAME_VERSION = " (SOSDET supports Songs of Syx V71, build 71.94)";
    /** The button's click action ({@code ClickableAbs.clickAction}, protected): where the panel's map holds the entry. */
    private static final Field CLICK_ACTION = field(CLICKABLE.ClickableAbs.class, "clickAction");
    /** The light's source of its time of day ({@code Light.time}, package-private), which the light test replaces. */
    private static final Field LIGHT_TIME = field(Light.class, "time");
    /** The light test slider's range. */
    private static final int LIGHT_MAX = 300;
    private static final String GENERATE_PATHS = "generate paths";

    static final String OFF_NOTICE = "is off in multiplayer.";
    static final String NO_DEV_TOOLS_NOTICE = "needs developer tools, which this session doesn't have.";
    static final String WATCHING_NOTICE = "can't be used while you only watch: in another player's city, the panels"
            + " work in your own city only.";
    static final String NOT_NOW_NOTICE = "can't be sent now (the game is loading or a step is running). Try again.";

    static final List<Command> ALL = List.of(
            new Command(WORLD_ID, "debugWorld", r -> apply(r, DebugEntries.WORLD)),
            new Command(CITY_ID, "debugCity", r -> apply(r, DebugEntries.CITY)));

    private Debug() {
    }

    // ---------------------------------------------------------------- hooks (patch 93-debug-panels)

    /** Hook in a panel's {@code get(name, ACTION)}: the button's click action, the entry's action inside. */
    public static ACTION action(ACTION action) {
        return DebugEntry.action(action);
    }

    /**
     * Hook in a panel's {@code get(name, BOOLEAN_MUTABLE)}: the checkbox's click action, which sets the toggle to the
     * checkbox's new value (the checkbox's {@code clickA} only flips it).
     */
    public static ACTION toggle(CLICKABLE box, BOOLEAN_MUTABLE toggle) {
        return DebugEntry.toggle(box, toggle);
    }

    /** Hook in the world and city panels' {@code add(PLACABLE)} overloads: the arming action, marked with its tool. */
    public static ACTION placer(PLACABLE tool, ACTION arm) {
        return new DebugEntry.Placer(tool, arm);
    }

    /**
     * Hook in {@code IDebugPanelAbs}'s constructor, before it clears the panel's static map: every entry learns its
     * panel and key, and a session keeps the panel's entries, for the appliers and the mod's test tooling.
     */
    public static void panelBuilt(Object panel, TreeMap<CharSequence, CLICKABLE> map) {
        int p = panel instanceof IDebugPanelWorld ? DebugEntries.WORLD_PANEL
                : panel instanceof IDebugPanelSett ? DebugEntries.CITY_PANEL : DebugEntries.GENERAL;
        TreeMap<String, DebugEntry> built = new TreeMap<>();
        for (Map.Entry<CharSequence, CLICKABLE> m : map.entrySet()) {
            Object a = clickAction(m.getValue());
            if (a instanceof DebugEntry) {
                DebugEntry e = (DebugEntry) a;
                String key = m.getKey().toString();
                e.keyed(p, key);
                built.put(key, e);
            }
        }
        DebugPanels d = Hooks.debugPanels();
        if (d != null) {
            if (p == DebugEntries.GENERAL) {
                d.arming().clear(); // a new game's view: its tools are new
                d.clearEventInfos(); // and its popups
            }
            d.keep(p, built);
        }
    }

    /** Hook in the event engine popup's Expire ({@code UIEventDebug}): true when the click is taken (sent or refused). */
    public static boolean eventExpire() {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return false;
        }
        send(d, DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, DebugEntries.EXPIRE, "", 0, 0, d.nextClick());
        return true;
    }

    /**
     * Hook in an event's row of the event engine popup: the event forced. True when the click is taken (sent or
     * refused); {@code info}, the popup that lists what the event picked, opens on this PC when the command applies.
     */
    public static boolean eventForce(Event e, ACTION info) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return false;
        }
        int click = d.nextClick();
        if (send(d, DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, DebugEntries.FORCE, e.key, e.allIndex, 0, click)) {
            d.eventInfo(click, info);
        }
        return true;
    }

    /** Hook in a slider of the weather panel ({@code UIWeather}): {@code value} 0 to 100. True when the move is taken. */
    public static boolean weather(WeatherThing thing, int value) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return false;
        }
        LIST<WeatherThing> all = SETT.WEATHER().all();
        int index = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i) == thing) {
                index = i;
            }
        }
        if (index < 0) {
            throw new IllegalStateException("SOSDET: a weather slider for no weather of the city's (" + thing + ")");
        }
        // a slider sends each new value; its repeats of one value may be dropped, so it counts no clicks
        send(d, DebugEntries.CITY_PANEL, DebugEntries.WEATHER, DebugEntries.SET, "", index, value, 0);
        return true;
    }

    /**
     * Hook in the light test's popup ({@code Light}, patch 40-cosmetic): without a session the game's own slider value,
     * which becomes the light's time of day. In a session the slider shows the session's time of day and sends each
     * move as a world command, which sets it on every PC (the city's AI reads night and day from it).
     */
    public static INT.INTE lightTest(INT.IntImp vanilla) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return vanilla;
        }
        return new INT.INTE() {
            @Override
            public int min() {
                return 0;
            }

            @Override
            public int max() {
                return LIGHT_MAX;
            }

            @Override
            public int get() {
                return Math.max(0, DebugBoosts.book().light());
            }

            @Override
            public void set(int v) {
                send(d, DebugEntries.GENERAL, DebugEntries.LIGHT_TEST, DebugEntries.SET, "", 0, v, 0);
            }
        };
    }

    /**
     * Hook in the debug entries that add a booster ({@code noble galore}, patch 96-cmd-names; {@code unlockrooms},
     * 96-cmd-laws; {@code diplomacy + 10000}, 98-world-fixes): vanilla's {@code new BoosterValue(...).add(target)}
     * without a session; in one, a booster worth 1 for the human who clicked ({@link DebugBoosts}).
     */
    public static void boost(BValue vanilla, BSourceInfo info, double from, double to, boolean mul, Boostable target) {
        DebugBoosts.boost(vanilla, info, from, to, mul, target);
    }

    /**
     * The save section {@code SOSDET_DEBUG} was loaded (a game's load, a world resync, a view, a hot-join): the boosters
     * and the light's time of day it holds, put into the game as every PC holds them ({@code GameDebug}).
     */
    public static void bookLoaded(DebugBook book) {
        DebugPanels d = Hooks.debugPanels();
        if (d != null) {
            d.clearEventInfos(); // a load or a resync: the popups kept were for the game before
        }
        DebugBoosts.apply(book);
        if (book.light() >= 0) {
            setLight(book.light());
        }
    }

    /**
     * True for a boost value the world part may read live although the city report has no slot for it: a debug
     * booster's, added in the world part on every PC alike, which reads no city.
     */
    public static boolean everyPc(Object boostValue) {
        return boostValue instanceof DebugBoost;
    }

    // ---------------------------------------------------------------- placements (DebugPlacements)

    /** Hook in {@code PlacableSimpleTool}: a pixel point. True when taken (sent or refused), false to place as vanilla. */
    public static boolean placeSimple(Object tool, PlacableSimple p, int x, int y) {
        return DebugPlacements.simple(tool, p, x, y, false);
    }

    /** Hook in {@code PlacableSimpleTool}'s repeat while the button is held: as {@link #placeSimple}, once per tile. */
    public static boolean placeSimpleDrag(Object tool, PlacableSimple p, int x, int y) {
        return DebugPlacements.simple(tool, p, x, y, true);
    }

    /** Hook in {@code ToolPlacer.activate}: a tool manager arms a placer afresh ({@link DebugArming#fresh}). */
    public static void toolArming() {
        DebugPanels d = Hooks.debugPanels();
        if (d != null) {
            d.arming().fresh();
        }
    }

    /** Hook in {@code PlacableSimpleTileTool}: a tile. True when taken, false to place as vanilla. */
    public static boolean placeTile(Object tool, PlacableSimpleTile p, int tx, int ty) {
        return DebugPlacements.tile(tool, p, tx, ty);
    }

    /** Hook in {@code PlacableSingleTool}: the start tile of the flood. True when taken, false to place as vanilla. */
    public static boolean placeSingle(Object tool, PlacableSingle p, int tx, int ty) {
        return DebugPlacements.single(tool, p, tx, ty);
    }

    /** Hook in {@code PlacableFixedTool}: the tile clicked. True when taken, false to place as vanilla. */
    public static boolean placeFixed(Object tool, PlacableFixed p, int tx, int ty) {
        return DebugPlacements.fixed(tool, p, tx, ty);
    }

    /**
     * Hook in each placement tool's {@code activate} (patches 93, 96-cmd-tools): the tool takes up {@code placer}. Only a
     * tool a debug panel armed places as a debug command ({@link DebugArming}); the landing view's landing party, the
     * same object as the city panel's, places as vanilla.
     */
    public static void toolActivated(Object tool, PLACABLE placer) {
        DebugPlacements.activated(tool, placer);
    }

    // ---------------------------------------------------------------- a click (between steps, this PC)

    /**
     * A click on an entry: {@code value} is a checkbox's new value. Without a session, vanilla's click. Returns what
     * happened, as {@link DevEntry#SENT} and the others.
     */
    static int click(DebugEntry e, boolean value) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            e.run(value);
            return DevEntry.RAN;
        }
        int cls = e.key() == null ? DebugEntries.OFF : DebugEntries.classOf(e.panel(), e.key(), e.isPlacer());
        String why = refusal(d, cls);
        if (why != null) {
            notice(e.key(), why);
            return DevEntry.REFUSED;
        }
        if (cls == DebugEntries.PLACER) {
            DebugPlacements.arm(d, e, () -> e.run(value));
            return DevEntry.RAN;
        }
        if (cls == DebugEntries.LOCAL) {
            e.run(value);
            return DevEntry.RAN;
        }
        int n = d.nextClick();
        capture(cls, e.isToggle() ? DebugClick.toggle(e.panel(), e.key(), n, value)
                : DebugClick.press(e.panel(), e.key(), n));
        return DevEntry.SENT;
    }

    /** A follow-up control's click: sent (true), or refused with a notice (false). */
    private static boolean send(DebugPanels d, int panel, String key, String control, String text, int a, int b,
            int click) {
        int cls = DebugEntries.followUpClass(panel, key, control);
        String why = refusal(d, cls);
        if (why != null) {
            notice(key + ": " + control, why);
            return false;
        }
        capture(cls, DebugClick.followUp(panel, key, click, control, text, a, b));
        return true;
    }

    /** Why a click of this class can't go ahead on this PC now, or null. */
    static String refusal(DebugPanels d, int cls) {
        if (!d.devTools()) {
            return NO_DEV_TOOLS_NOTICE;
        }
        if (cls == DebugEntries.OFF) {
            return OFF_NOTICE;
        }
        if (cls == DebugEntries.LOCAL || cls == DebugEntries.PLACER) {
            return null;
        }
        if (Hooks.watchOnly()) {
            return WATCHING_NOTICE;
        }
        if (!Commands.capturing()) {
            return NOT_NOW_NOTICE;
        }
        return null;
    }

    static void capture(int cls, DebugClick c) {
        Commands.capture(c.write(new CmdWriter(cls == DebugEntries.WORLD ? WORLD_ID : CITY_ID)));
    }

    /**
     * On this PC only: the click's refusal, beside the mouse for a few seconds. Never a window that waits for its
     * dismissal: the full-screen prompt holds this PC's steps, and every other PC waits for them.
     */
    static void notice(String what, String why) {
        String text = "SOSDET: the debug entry '" + what + "' " + why;
        DebugPanels d = Hooks.debugPanels();
        if (d == null || d.noticeDue(text)) {
            VIEW.timeBox().error(text);
        }
    }

    // ---------------------------------------------------------------- apply (inside the step)

    /**
     * Applies a debug command of class {@code cls}: in the world part as the human who clicked, or at the step's start
     * in the clicker's city. Skipped on every PC alike when the entry or the popup's target is gone, or its class is not
     * the command's (another engine build).
     */
    private static boolean apply(CmdReader r, int cls) {
        DebugClick c = DebugClick.read(r);
        if (c.kind() == DebugClick.FOLLOW_UP) {
            boolean applied = DebugEntries.followUpClass(c.panel(), c.key(), c.control()) == cls && applyFollowUp(c);
            if (!applied && DebugEntries.FORCE.equals(c.control()) && Hooks.issuedHere()) {
                Hooks.debugPanels().takeEventInfo(c.click()); // skipped: its popup never opens
            }
            return applied;
        }
        DebugPanels d = Hooks.debugPanels();
        DebugEntry e = d.entries(c.panel()).get(c.key());
        if (c.kind() == DebugClick.PLACE) {
            return e != null && e.isPlacer() && DebugEntries.placeClass(c.panel(), c.key()) == cls
                    && DebugPlacements.apply(e, c.panel(), c.place());
        }
        if (e == null || DebugEntries.classOf(c.panel(), c.key(), e.isPlacer()) != cls
                || e.isToggle() != (c.kind() == DebugClick.TOGGLE)) {
            return false;
        }
        e.run(c.value());
        if (c.panel() == DebugEntries.WORLD_PANEL && GENERATE_PATHS.equals(c.key())) {
            sosdet.game.GameCarve.relinkAfterPathsGenerated(); // the carved city-states' links vanilla's generation drops
        }
        return true;
    }

    private static boolean applyFollowUp(DebugClick c) {
        if (DebugEntries.LIGHT_TEST.equals(c.key())) {
            if (c.b() < 0 || c.b() > LIGHT_MAX) {
                return false;
            }
            DebugBoosts.book().light(c.b());
            setLight(c.b());
            return true;
        }
        if (DebugEntries.WEATHER.equals(c.key())) {
            LIST<WeatherThing> all = SETT.WEATHER().all();
            if (c.a() < 0 || c.a() >= all.size() || c.b() < 0 || c.b() > 100) {
                return false;
            }
            all.get(c.a()).setD(c.b() / 100.0);
            return true;
        }
        EVENT_HANDLER h = GAME.EVENT();
        if (DebugEntries.EXPIRE.equals(c.control())) {
            if (h.current() == null) {
                return false; // the popup's Expire is active only with an event under way
            }
            h.expire();
            return true;
        }
        Event e = h.read(c.a(), c.text());
        if (e == null) {
            return false;
        }
        h.set(e, false, false, true, true);
        if (Hooks.issuedHere()) {
            ACTION info = Hooks.debugPanels().takeEventInfo(c.click());
            if (info != null) {
                info.exe(); // the popup of what the event picked, on the clicker's PC only
            }
        }
        return true;
    }

    /** The light's time of day, as vanilla's light test sets it: a slider value of 0 to 300 over the day. */
    private static void setLight(int value) {
        try {
            LIGHT_TIME.set(TIME.light(), new INT.IntImp(value, 0, LIGHT_MAX));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot set Light.time" + GAME_VERSION, e);
        }
    }

    // ---------------------------------------------------------------- the API (Engine.devEntries, devPress)

    /** The panel's entries as this PC's game last built them, in key order. */
    public static List<DevEntry> entries(int panel) {
        List<DevEntry> out = new ArrayList<>();
        for (DebugEntry e : Hooks.debugPanels().entries(panel).values()) {
            int kind = e.isPlacer() ? DevEntry.PLACER : e.isToggle() ? DevEntry.TOGGLE : DevEntry.ACTION;
            out.add(new DevEntry(panel, e.key(), kind, DebugEntries.classOf(panel, e.key(), e.isPlacer())));
        }
        return out;
    }

    /**
     * Presses the entry as a click on its button does, through the same path; a checkbox flips from the toggle's value.
     * Returns {@link DevEntry#SENT} and the others.
     */
    public static int press(int panel, String key) {
        DebugEntry e = Hooks.debugPanels().entries(panel).get(key);
        if (e == null) {
            return DevEntry.UNKNOWN;
        }
        boolean value = false;
        if (e.isToggle()) {
            value = !e.toggle.is();
            e.box.selectedSet(value);
        }
        return click(e, value);
    }

    /** {@code Engine.devPlace}: a placement with a placer entry's tool, as {@link DebugPlacements#devPlace}. */
    public static int place(int panel, String key, int x1, int y1, int w, int h) {
        return DebugPlacements.devPlace(panel, key, x1, y1, w, h);
    }

    // ---------------------------------------------------------------- reflection

    private static Object clickAction(CLICKABLE c) {
        if (!(c instanceof CLICKABLE.ClickableAbs)) {
            return null;
        }
        try {
            return CLICK_ACTION.get(c);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read ClickableAbs.clickAction" + GAME_VERSION, e);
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
}
