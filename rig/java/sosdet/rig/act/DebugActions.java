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
        default:
            return false;
        }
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
