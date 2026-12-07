package sosdet.rig.act;

import java.util.ArrayList;
import java.util.List;

import sosdet.DevEntry;
import sosdet.Engine;
import sosdet.game.cmd.DebugEntries;
import sosdet.rig.Rig;

/**
 * The game's developer debug panels in a rig run (plan 0024), through the engine's API as the mod's test tooling uses
 * it. {@code devtools 1|0}: this copy's session gets developer tools. {@code debugkeys}: lists every panel's entries
 * with their class and reports, as a {@code debugkeys} event the runner checks, every key the engine's table doesn't
 * know. {@code debugpress <panel> <key words>}: presses one entry. {@code debugsweep <panel> <class>}: presses every
 * entry of that class ({@code world}, {@code city}, {@code local}) in that panel ({@code general}, {@code world},
 * {@code city}), as a click on each would.
 */
public final class DebugActions {

    private DebugActions() {
    }

    public static boolean run(String[] a) {
        switch (a[0]) {
        case "devtools": {
            boolean on = a.length < 2 || !"0".equals(a[1]);
            Rig.later(() -> {
                Engine.devTools(on);
                Rig.note("developer tools " + (on ? "on" : "off"));
            });
            return true;
        }
        case "debugkeys":
            Rig.later(DebugActions::keys);
            return true;
        case "debugpress": {
            int panel = panel(a[1]);
            String key = String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length));
            Rig.later(() -> Rig.note("debugpress " + DebugEntries.panelName(panel) + " '" + key + "': "
                    + result(Engine.devPress(panel, key))));
            return true;
        }
        case "debugsweep": {
            int panel = panel(a[1]);
            int cls = cls(a[2]);
            Rig.later(() -> sweep(panel, cls));
            return true;
        }
        case "debugplacesweep": { // debugplacesweep world|city: every placer of that panel, once, near this human's capital or throne
            int panel = panel(a[1]);
            Rig.later(() -> placeSweep(panel));
            return true;
        }
        case "debugpopups": // the event engine's forced event and Expire, a weather slider and the light test's slider
            Rig.later(DebugActions::popups);
            return true;
        default:
            return false;
        }
    }

    /**
     * Places with every placer of the panel through the engine's API, as the mod's sweep will: the world's over 2 by 2
     * tiles two tiles from this human's capital (a single-tile tool, such as an army's, on the capital's centre, which
     * the path network holds), the city's over 2 by 2 tiles eight tiles from the throne.
     */
    private static void placeSweep(int panel) {
        int x;
        int y;
        int sx;
        int sy;
        if (panel == DebugEntries.WORLD_PANEL) {
            sx = game.faction.FACTIONS.player().capitolRegion().cx();
            sy = game.faction.FACTIONS.player().capitolRegion().cy();
            x = sx + 2;
            y = sy + 2;
        } else {
            sx = settlement.room.main.throne.THRONE.coo().x() + 8;
            sy = settlement.room.main.throne.THRONE.coo().y() + 8;
            x = sx;
            y = sy;
        }
        StringBuilder done = new StringBuilder();
        int n = 0;
        for (DevEntry e : Engine.devEntries(panel)) {
            if (e.kind() != DevEntry.PLACER || e.cls() != DevEntry.ARMS_TOOL) {
                continue;
            }
            n++;
            boolean oneTile = e.key().startsWith("army");
            int r = oneTile ? Engine.devPlace(panel, e.key(), sx, sy, 1, 1) : Engine.devPlace(panel, e.key(), x, y, 2, 2);
            done.append(e.key()).append('=').append(result(r)).append("; ");
        }
        Rig.note("debugplacesweep " + DebugEntries.panelName(panel) + " at step " + Engine.step() + ", " + n
                + " placers: " + done);
    }

    /** The popups' controls, each through the hook its control calls. */
    private static void popups() {
        settlement.weather.WeatherThing w = settlement.main.SETT.WEATHER().all().get(0);
        boolean weather = sosdet.game.cmd.Debug.weather(w, 60);
        util.data.INT.INTE light = sosdet.game.cmd.Debug.lightTest(new util.data.INT.IntImp(0, 300));
        light.set(150);
        game.event.engine.Event forced = null;
        try {
            java.lang.reflect.Field f = game.event.engine.Event.class.getDeclaredField("all");
            f.setAccessible(true);
            snake2d.util.sets.LIST<?> all = (snake2d.util.sets.LIST<?>) f.get(null);
            forced = all.size() == 0 ? null : (game.event.engine.Event) all.get(0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: cannot read Event.all", e);
        }
        boolean event = forced != null
                && sosdet.game.cmd.Debug.eventForce(forced, () -> Rig.note("the forced event's popup opened here"));
        Rig.note("debugpopups at step " + Engine.step() + ": weather " + weather + ", light 150, event "
                + (forced == null ? "none" : forced.key + " " + event));
        Rig.later(() -> Rig.note("event engine expire: " + sosdet.game.cmd.Debug.eventExpire()));
    }

    private static void keys() {
        StringBuilder all = new StringBuilder();
        List<String> unknown = new ArrayList<>();
        int[] counts = new int[DebugEntries.PANELS];
        for (int p = 0; p < DebugEntries.PANELS; p++) {
            for (DevEntry e : Engine.devEntries(p)) {
                counts[p]++;
                all.append(DebugEntries.panelName(p)).append('/').append(e.key()).append('=')
                        .append(DebugEntries.className(e.cls())).append("; ");
                if (!DebugEntries.known(p, e.key(), e.kind() == DevEntry.PLACER)) {
                    unknown.add(DebugEntries.panelName(p) + "/" + e.key());
                }
            }
        }
        Rig.note("debug panels: " + all);
        Rig.event("debugkeys", "\"general\":" + counts[0] + ",\"world\":" + counts[1] + ",\"city\":" + counts[2]
                + ",\"unknown\":" + unknown.size() + ",\"keys\":\"" + String.join(", ", unknown).replace("\"", "'")
                + "\"");
    }

    private static void sweep(int panel, int cls) {
        StringBuilder done = new StringBuilder();
        int n = 0;
        for (DevEntry e : Engine.devEntries(panel)) {
            if (e.cls() != cls) {
                continue;
            }
            n++;
            done.append(e.key()).append('=').append(result(Engine.devPress(panel, e.key()))).append("; ");
        }
        Rig.note("debugsweep " + DebugEntries.panelName(panel) + " " + DebugEntries.className(cls) + " at step "
                + Engine.step() + ", " + n + " entries: " + done);
    }

    private static String result(int r) {
        switch (r) {
        case DevEntry.SENT:
            return "sent";
        case DevEntry.RAN:
            return "ran";
        case DevEntry.REFUSED:
            return "refused";
        default:
            return "unknown";
        }
    }

    private static int panel(String name) {
        for (int p = 0; p < DebugEntries.PANELS; p++) {
            if (DebugEntries.panelName(p).equals(name)) {
                return p;
            }
        }
        throw new IllegalArgumentException("SOSDET rig: no debug panel " + name);
    }

    private static int cls(String name) {
        for (int c = DebugEntries.OFF; c <= DebugEntries.PLACER; c++) {
            if (DebugEntries.className(c).equals(name)) {
                return c;
            }
        }
        throw new IllegalArgumentException("SOSDET rig: no debug entry class " + name);
    }
}
