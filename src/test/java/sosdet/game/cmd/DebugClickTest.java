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
        byte[] placement = new CmdWriter(Debug.WORLD_ID).i(1).s("armybig").i(1).i(DebugClick.PLACE).bytes();
        assertThrows(IllegalStateException.class, () -> DebugClick.read(new CmdReader(placement)),
                "kind 3 is the placer stage's; until then no applier reads it");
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
