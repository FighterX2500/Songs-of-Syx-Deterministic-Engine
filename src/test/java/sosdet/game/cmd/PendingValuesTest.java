package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;

import org.junit.jupiter.api.Test;

import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;

/**
 * A setting's input in a session (co-op, 2026-11-29: the immigration "Auto admit limit" stuck at 8,050): it shows this
 * PC's latest value until the command applies, and a run of edits goes as its latest value.
 */
class PendingValuesTest {

    private static final long MS = 1_000_000L;
    private static final byte[] K = new CmdWriter(Laws.ADMIT_AUTO).i(3).bytes();
    private static final byte[] OTHER = new CmdWriter(Laws.ADMIT_AUTO).i(4).bytes();

    private static byte[] command(byte[] key, int value) {
        return ByteBuffer.allocate(key.length + 4).put(key).putInt(value).array();
    }

    private static int valueOf(byte[] payload) {
        CmdReader r = new CmdReader(payload);
        r.i();
        return r.i();
    }

    @Test
    void aValueAlreadySetIsNotSent() {
        PendingValues p = new PendingValues();
        p.edit(K, 40, 40, 0);
        assertTrue(p.isEmpty());
        assertEquals(40, p.shown(K, 40, 0, 0));
    }

    /** The stuck input: each "-" counted from the game's value, so the same command went again and was dropped. */
    @Test
    void theInputShowsTheLatestEditUntilItApplies() {
        PendingValues p = new PendingValues();
        p.edit(K, 8049, 8050, 0);
        assertEquals(8049, p.shown(K, 8050, 0, 0));
        p.edit(K, 8048, 8050, 10 * MS); // the next press counts from what the input shows
        assertEquals(8048, p.shown(K, 8050, 0, 10 * MS));
        List<byte[]> due = p.due(5, 10 * MS + PendingValues.QUIET_NANOS, false);
        assertEquals(1, due.size());
        assertArrayEquals(command(K, 8048), due.get(0));
        assertEquals(8048, p.shown(K, 8050, 20, 400 * MS)); // on its way: the game still has 8,050
        p.reached(command(K, 8048));
        assertTrue(p.isEmpty());
        assertEquals(8048, p.shown(K, 8048, 40, 500 * MS));
    }

    /** Typing 8, 80, 800, 8000: the digits in between never go out. */
    @Test
    void editsInQuickSuccessionSendOnlyTheLatest() {
        PendingValues p = new PendingValues();
        long t = 0;
        for (int v : new int[] {8, 80, 800, 8000}) {
            p.edit(K, v, 8050, t);
            assertTrue(p.due(0, t, false).isEmpty()); // still typing
            t += 100 * MS;
        }
        List<byte[]> due = p.due(0, t - 100 * MS + PendingValues.QUIET_NANOS, false);
        assertEquals(1, due.size());
        assertEquals(8000, valueOf(due.get(0)));
        assertTrue(p.due(0, t + 10 * PendingValues.QUIET_NANOS, false).isEmpty()); // sent once
    }

    /** A drag that never pauses still sends its value now and then. */
    @Test
    void aLongDragSendsAfterTheLongestHold() {
        PendingValues p = new PendingValues();
        long t = 0;
        int sent = 0;
        for (int v = 1; t <= PendingValues.MAX_HOLD_NANOS + 16 * MS; v++, t += 16 * MS) {
            p.edit(K, v, 0, t);
            sent += p.due(0, t, false).size();
        }
        assertEquals(1, sent);
    }

    @Test
    void anotherCommandSendsTheWaitingSettingsFirst() {
        PendingValues p = new PendingValues();
        p.edit(K, 5, 0, 0);
        p.edit(OTHER, 6, 0, 0);
        List<byte[]> due = p.due(0, 1, true);
        assertEquals(2, due.size());
        assertArrayEquals(command(K, 5), due.get(0)); // in the order the player edited them
        assertArrayEquals(command(OTHER, 6), due.get(1));
    }

    /** Back to the game's value while another is on its way: that value must go too, or the first one would win. */
    @Test
    void goingBackToTheGamesValueWhileAnotherIsOnItsWayIsSent() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        assertEquals(1, p.due(0, PendingValues.QUIET_NANOS, false).size());
        p.edit(K, 40, 40, PendingValues.QUIET_NANOS);
        List<byte[]> due = p.due(0, 2 * PendingValues.QUIET_NANOS, false);
        assertEquals(1, due.size());
        assertEquals(40, valueOf(due.get(0)));
    }

    @Test
    void backToTheGamesValueBeforeAnythingWasSentSendsNothing() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.edit(K, 40, 40, MS);
        assertTrue(p.isEmpty());
        assertTrue(p.due(0, PendingValues.MAX_HOLD_NANOS, true).isEmpty());
    }

    @Test
    void backToTheValueOnItsWaySendsNothingMore() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.due(0, PendingValues.QUIET_NANOS, false);
        p.edit(K, 60, 40, PendingValues.QUIET_NANOS);
        p.edit(K, 50, 40, PendingValues.QUIET_NANOS + MS);
        assertTrue(p.due(0, PendingValues.MAX_HOLD_NANOS * 4, false).isEmpty());
        assertEquals(50, p.shown(K, 40, 0, PendingValues.MAX_HOLD_NANOS * 4));
    }

    /** 50 then 60 on their way: the input shows 60 while 50 applies, and no flicker back to the game's value. */
    @Test
    void anOlderCommandApplyingKeepsTheNewerValueShown() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.due(0, PendingValues.QUIET_NANOS, false);
        p.edit(K, 60, 40, PendingValues.QUIET_NANOS);
        p.due(0, 2 * PendingValues.QUIET_NANOS, false);
        p.reached(command(K, 50));
        assertEquals(60, p.shown(K, 50, 30, 0));
        p.reached(command(K, 60));
        assertTrue(p.isEmpty());
    }

    /** A pause runs no steps: the edit stays shown however long the pause lasts, and applies after it. */
    @Test
    void anEditInAPauseStaysShownForAsLongAsThePause() {
        PendingValues p = new PendingValues();
        p.edit(K, 5000, 8050, 0);
        p.due(100, PendingValues.QUIET_NANOS, false);
        assertEquals(5000, p.shown(K, 8050, 100, 3_600_000 * MS)); // an hour later, at the same step
    }

    /** Dropped by a resync or a watch-only PC: once steps ran and time passed, the game's value shows again. */
    @Test
    void aCommandThatNeverReachesItsStepGoesStale() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.due(0, 0, true);
        assertEquals(50, p.shown(K, 40, PendingValues.STALE_MIN_STEPS + 1, PendingValues.STALE_NANOS));
        assertEquals(40, p.shown(K, 40, PendingValues.STALE_MIN_STEPS + 1, PendingValues.STALE_NANOS + 1));
        assertTrue(p.isEmpty());
        p.edit(K, 50, 40, 0);
        p.due(0, 0, true);
        assertEquals(40, p.shown(K, 40, PendingValues.STALE_STEPS + 1, 0));
    }

    @Test
    void otherCommandsAndOtherTargetsLeaveTheEntryAlone() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.due(0, 0, true);
        p.reached(command(OTHER, 50));
        p.reached(new CmdWriter(Laws.ADMIT).i(3).i(50).i(1).bytes()); // another shape
        p.reached(K);
        assertEquals(50, p.shown(K, 40, 0, 0));
        assertEquals(7, p.shown(OTHER, 7, 0, 0));
    }

    @Test
    void aLoadClearsEverything() {
        PendingValues p = new PendingValues();
        p.edit(K, 50, 40, 0);
        p.clear();
        assertTrue(p.isEmpty());
        assertEquals(40, p.shown(K, 40, 0, 0));
    }

    @Test
    void anUnknownGameValueAlwaysSendsTheFirstEdit() {
        PendingValues p = new PendingValues();
        p.edit(K, PendingValues.UNKNOWN + 1, PendingValues.UNKNOWN, 0);
        p.edit(OTHER, 0, PendingValues.UNKNOWN, 0);
        assertEquals(2, p.due(0, 0, true).size());
    }

    /** City commands: in own-city mode they act on their issuer's city alone, as the setting did before. */
    @Test
    void theTradeSettingsAreCityCommandsWithIdsOfTheirOwn() {
        int[] ids = {Laws.BUY_LIMIT, Laws.BUY_PRICE_CAP, Laws.BUY_MIN_MONEY, Laws.SELL_LIMIT, Laws.SELL_PRICE_CAP};
        int[] taken = {Laws.TOURIST_PERMIT, Laws.RACE_ORDER, Laws.FAMILY_REF_REMOVE};
        for (int i = 0; i < ids.length; i++) {
            assertFalse(CommandParts.world(ids[i]));
            assertFalse(CommandParts.everyPc(ids[i]));
            for (int j = 0; j < i; j++) {
                assertTrue(ids[i] != ids[j]);
            }
            for (int t : taken) {
                assertTrue(ids[i] != t);
            }
        }
    }
}
