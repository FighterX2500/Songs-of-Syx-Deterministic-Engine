package sosdet.game.cmd;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import game.GAME;
import game.event.engine.EVENT_HANDLER;
import game.boosting.BOOSTABLES;
import game.boosting.BOOSTABLE_O;
import game.boosting.BSourceInfo;
import game.boosting.BValue;
import game.boosting.Boostable;
import game.boosting.Booster;
import game.boosting.BoosterValue;
import game.event.engine.Event;
import game.faction.FACTIONS;
import init.sprite.UI.UI;
import settlement.main.SETT;
import settlement.weather.WeatherThing;
import snake2d.util.color.COLOR;
import snake2d.util.gui.clickable.CLICKABLE;
import snake2d.util.misc.ACTION;
import snake2d.util.sets.LIST;
import sosdet.DevEntry;
import sosdet.Hooks;
import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;
import util.data.BOOLEAN.BOOLEAN_MUTABLE;
import view.main.VIEW;
import view.sett.IDebugPanelSett;
import view.tool.PLACABLE;
import view.world.panel.IDebugPanelWorld;

/**
 * The game's developer debug panels in a session (plan 0024), ids 9100-9199. A click on an entry runs it as vanilla
 * without a session. In one, with developer tools on ({@code Engine.devTools}), it goes by the entry's class
 * ({@link DebugEntries}): a WORLD entry is a command applied in the world part on every PC, as the human who clicked; a
 * CITY entry a command applied at the step's start where the clicker's city runs; a LOCAL entry or a placer's arming
 * runs at once. Refused with a notice: an OFF entry, any entry with developer tools off, and a command while this PC
 * only watches (a viewer stays watch-only, decision D4) or can't send one. The popup controls of two entries are
 * commands too: the event engine's Expire and its forcing of an event, and the weather's sliders.
 *
 * <p>9100 is a world command, 9101 a city one; both carry a {@link DebugClick}. The applier finds the entry by panel
 * and key in the panels as this PC's game last built them, re-checks its class, and runs what vanilla's button ran.
 */
public final class Debug {

    static final int WORLD_ID = 9100;
    static final int CITY_ID = 9101;

    private static final String GAME_VERSION = " (SOSDET supports Songs of Syx V71, build 71.44)";
    /** The button's click action ({@code ClickableAbs.clickAction}, protected): where the panel's map holds the entry. */
    private static final Field CLICK_ACTION = field(CLICKABLE.ClickableAbs.class, "clickAction");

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
            d.keep(p, built);
        }
    }

    /** Hook in the event engine popup's Expire ({@code UIEventDebug}): true when the click is taken (sent or refused). */
    public static boolean eventExpire() {
        return followUp(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, DebugEntries.EXPIRE, "", 0, 0, false);
    }

    /**
     * Hook in an event's row of the event engine popup: the event forced. True when the click is taken (sent or
     * refused); the popup that lists what the event picked then stays shut, as the event starts at a later step.
     */
    public static boolean eventForce(Event e) {
        return followUp(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, DebugEntries.FORCE, e.key, e.allIndex, 0, false);
    }

    /** Hook in a slider of the weather panel ({@code UIWeather}): {@code value} 0 to 100. True when the move is taken. */
    public static boolean weather(WeatherThing thing, int value) {
        if (Hooks.debugPanels() == null) {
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
        return followUp(DebugEntries.CITY_PANEL, DebugEntries.WEATHER, DebugEntries.SET, "", index, value, true);
    }

    /**
     * Hook in {@code Emissaries}' {@code diplomacy + 10000} (patch 98-world-fixes): its booster's value, 1 for the human
     * {@code FACTIONS.player()} is (the one who clicked, in the world part) and 0 for every other faction.
     */
    public static BValue playerBoost() {
        int human = FACTIONS.player().index();
        DebugPanels d = Hooks.debugPanels();
        if (d != null) {
            d.diplomacyBoost(human);
        }
        return new DebugBoost(human);
    }

    /**
     * After a load (a battle's start or end, a view, a resync): the {@code diplomacy + 10000} boosters this session
     * added and the load lost (no save holds a booster), put back, so every PC's world part reads them alike again.
     */
    public static void afterLoad() {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return;
        }
        Boostable diplomacy = BOOSTABLES.CIVICS().DIPLOMACY;
        for (int h = 0; h < FACTIONS.MAX(); h++) {
            int want = d.diplomacyBoosts(h);
            if (want == 0) {
                continue;
            }
            int human = h;
            int[] have = {0};
            BOOSTABLE_O count = v -> {
                if (v instanceof DebugBoost && ((DebugBoost) v).human == human) {
                    have[0]++;
                }
                return 0;
            };
            for (Booster b : diplomacy.all()) {
                b.get(count);
            }
            for (int i = have[0]; i < want; i++) {
                // as Emissaries' diplomacy + 10000 adds it
                new BoosterValue(new DebugBoost(human), new BSourceInfo("cheat", UI.icons().s.admin), 0, 10000, false)
                        .add(diplomacy);
            }
        }
    }

    /**
     * True for a boost value the world part may read live although the city report has no slot for it: a debug
     * booster's, added in the world part on every PC alike, which reads no city.
     */
    public static boolean everyPc(Object boostValue) {
        return boostValue instanceof DebugBoost;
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
        if (cls == DebugEntries.LOCAL || cls == DebugEntries.PLACER) {
            e.run(value);
            return DevEntry.RAN;
        }
        int n = d.nextClick();
        capture(cls, e.isToggle() ? DebugClick.toggle(e.panel(), e.key(), n, value)
                : DebugClick.press(e.panel(), e.key(), n));
        return DevEntry.SENT;
    }

    /** A follow-up control's click: false without a session (vanilla's), true when sent or refused. */
    private static boolean followUp(int panel, String key, String control, String text, int a, int b, boolean slider) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            return false;
        }
        int cls = DebugEntries.followUpClass(panel, key, control);
        String why = refusal(d, cls);
        if (why != null) {
            notice(key + ": " + control, why);
            return true;
        }
        // a slider sends each new value; its repeats of one value may be dropped, so it counts no clicks
        capture(cls, DebugClick.followUp(panel, key, slider ? 0 : d.nextClick(), control, text, a, b));
        return true;
    }

    /** Why a click of this class can't go ahead on this PC now, or null. */
    private static String refusal(DebugPanels d, int cls) {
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

    private static void capture(int cls, DebugClick c) {
        Commands.capture(c.write(new CmdWriter(cls == DebugEntries.WORLD ? WORLD_ID : CITY_ID)));
    }

    /** On this PC only: the click's refusal. */
    private static void notice(String what, String why) {
        VIEW.inters().fullScreen.activate("SOSDET: the debug entry '" + what + "' " + why, COLOR.WHITE100, null);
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
            return DebugEntries.followUpClass(c.panel(), c.key(), c.control()) == cls && applyFollowUp(c);
        }
        DebugPanels d = Hooks.debugPanels();
        DebugEntry e = d.entries(c.panel()).get(c.key());
        if (e == null || DebugEntries.classOf(c.panel(), c.key(), e.isPlacer()) != cls
                || e.isToggle() != (c.kind() == DebugClick.TOGGLE)) {
            return false;
        }
        e.run(c.value());
        return true;
    }

    private static boolean applyFollowUp(DebugClick c) {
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
        return true;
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
