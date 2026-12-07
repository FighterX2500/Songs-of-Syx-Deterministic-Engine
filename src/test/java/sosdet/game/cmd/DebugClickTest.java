package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;

/** A debug panel click as a command's arguments (plan 0024): the codec, and the parts its two ids apply in. */
class DebugClickTest {

    private static DebugClick roundTrip(int id, DebugClick c) {
        byte[] payload = c.write(new CmdWriter(id)).bytes();
        CmdReader r = new CmdReader(payload);
        assertEquals(id, r.id());
        DebugClick back = DebugClick.read(r);
        r.end(); // the applier reads every byte the hook wrote
        return back;
    }

    @Test
    void aPressAToggleAndAFollowUpReadBackAsWritten() {
        DebugClick press = DebugClick.press(DebugEntries.GENERAL, "add credits+", 7);
        assertEquals(press, roundTrip(Debug.CITY_ID, press));

        DebugClick toggle = DebugClick.toggle(DebugEntries.WORLD_PANEL, "toggle fow", 8, true);
        assertEquals(toggle, roundTrip(Debug.WORLD_ID, toggle));
        DebugClick off = DebugClick.toggle(DebugEntries.CITY_PANEL, "show roomjobs", 9, false);
        assertEquals(off, roundTrip(Debug.CITY_ID, off));

        DebugClick force = DebugClick.followUp(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, 10,
                DebugEntries.FORCE, "Ørn's festival", 42, 0);
        assertEquals(force, roundTrip(Debug.CITY_ID, force));
        DebugClick slider = DebugClick.followUp(DebugEntries.CITY_PANEL, DebugEntries.WEATHER, 0, DebugEntries.SET, "",
                2, 73);
        assertEquals(slider, roundTrip(Debug.CITY_ID, slider));
    }

    /** Each tool's placement reads back as written: the tool, the undo, the geometry, the options, an area's tiles. */
    @Test
    void everyToolsPlacementReadsBackAsWritten() {
        int[][] tools = {{DebugPlace.SIMPLE, 1234, 567, 0, 0}, {DebugPlace.TILE, 40, 41, 0, 0},
            {DebugPlace.SINGLE, 200, 201, 0, 0}, {DebugPlace.FIXED, 30, 31, 3, 1}, {DebugPlace.SECOND, 900, 910, 870, 880}};
        for (int[] t : tools) {
            DebugPlace p = new DebugPlace(t[0], t[0] == DebugPlace.TILE, t[1], t[2], t[3], t[4], null, "01-1");
            DebugClick c = DebugClick.place(DebugEntries.CITY_PANEL, "humanoids: anything", 5, p);
            assertEquals(c, roundTrip(Debug.CITY_ID, c), "tool " + t[0]);
        }
        // an oval-ish drag: the area keeps its tiles, not just its rectangle
        TileArea tiles = TileArea.of(10, 20, 5, 4, (x, y) -> (x + y) % 3 != 0);
        DebugPlace drag = new DebugPlace(DebugPlace.MULTI, true, 2, 0, 0, 0, tiles, "");
        DebugClick back = roundTrip(Debug.WORLD_ID, DebugClick.place(DebugEntries.WORLD_PANEL, "forest", 6, drag));
        DebugPlace p = back.place();
        assertEquals(DebugPlace.MULTI, p.tool());
        assertTrue(p.undo());
        assertEquals(2, p.a());
        assertEquals("", p.options());
        assertEquals(tiles.count, p.area().count);
        for (int y = 19; y < 25; y++) {
            for (int x = 9; x < 16; x++) {
                assertEquals(tiles.is(x, y), p.area().is(x, y), x + "," + y);
            }
        }
    }

    /** A second click on one entry must not be dropped as a repeat (AiLog drops a payload equal to the one before). */
    @Test
    void twoClicksOnOneEntryAreTwoDifferentPayloads() {
        byte[] first = DebugClick.press(DebugEntries.WORLD_PANEL, "rebellion", 1).write(new CmdWriter(Debug.WORLD_ID))
                .bytes();
        byte[] second = DebugClick.press(DebugEntries.WORLD_PANEL, "rebellion", 2).write(new CmdWriter(Debug.WORLD_ID))
                .bytes();
        assertFalse(Arrays.equals(first, second));
    }

    @Test
    void aClickOutsideTheKnownPanelsAndKindsFailsLoudly() {
        assertThrows(IllegalArgumentException.class, () -> DebugClick.press(3, "crash", 1));
        assertThrows(IllegalArgumentException.class, () -> DebugClick.press(-1, "crash", 1));
        assertThrows(IllegalArgumentException.class, () -> DebugClick.press(0, null, 1));
        byte[] unknown = new CmdWriter(Debug.WORLD_ID).i(1).s("armybig").i(1).i(DebugClick.PLACE + 1).bytes();
        assertThrows(IllegalStateException.class, () -> DebugClick.read(new CmdReader(unknown)), "a kind of a later engine");
        assertThrows(IllegalArgumentException.class, () -> new DebugPlace(DebugPlace.MULTI, false, 0, 0, 0, 0, null, ""),
                "an area tool's placement carries its area");
        assertThrows(IllegalArgumentException.class, () -> new DebugPlace(DebugPlace.TILE, false, 1, 2, 0, 0, null, "1x"),
                "options are 0, 1 or -");
    }

    /** A world entry applies in the world part on every PC; a city entry where the clicker's city runs (ADR 0005). */
    @Test
    void theWorldIdIsAWorldCommandAndTheCityIdIsNot() {
        assertTrue(CommandParts.world(Debug.WORLD_ID));
        assertTrue(CommandParts.everyPc(Debug.WORLD_ID));
        assertFalse(CommandParts.world(Debug.CITY_ID));
        assertFalse(CommandParts.everyPc(Debug.CITY_ID));
        assertNotEquals(Debug.WORLD_ID, Debug.CITY_ID);
        int[] taken = {Events.EVENT_CHOICE, Events.RAIDER_PAY, Events.RAIDER_ALLY_HELP, Events.KILLER_SUSPECT,
                Events.RAID_CAPITAL_TEST, Events.RAID_ALLY_TEST};
        for (int id : taken) {
            assertTrue(id < 9100, "the events' ids stay below the debug area: " + id);
        }
    }
}
