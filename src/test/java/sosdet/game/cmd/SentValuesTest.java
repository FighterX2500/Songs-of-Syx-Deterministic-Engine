package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The trade settings' sliders (co-op, 2026-11-29): one command per new value, not one a frame. */
class SentValuesTest {

    private static final long K = SentValues.key(Laws.BUY_LIMIT, 7);

    @Test
    void aValueAlreadySetIsNotSent() {
        SentValues s = new SentValues();
        assertFalse(s.send(K, 40, 40, 0));
    }

    @Test
    void aDraggedSliderSendsEachValueOnceUntilItApplies() {
        SentValues s = new SentValues();
        assertTrue(s.send(K, 50, 40, 0));
        assertFalse(s.send(K, 50, 40, 1_000)); // the next frames, the game still at 40
        assertTrue(s.send(K, 60, 40, 2_000));
        assertFalse(s.send(K, 60, 40, 3_000));
        s.applied(K, 50); // the older value applies: 60 is still on its way
        assertFalse(s.send(K, 60, 50, 4_000));
        s.applied(K, 60);
        assertFalse(s.send(K, 60, 60, 5_000));
    }

    /** Back to the game's value before the first command applied: that value must go too, or the first one would win. */
    @Test
    void goingBackToTheCurrentValueWhileAnotherIsOnItsWayIsSent() {
        SentValues s = new SentValues();
        assertTrue(s.send(K, 50, 40, 0));
        assertTrue(s.send(K, 40, 40, 1_000));
    }

    @Test
    void anotherPcsValueBetweenTwoOfOursDoesNotHoldOursBack() {
        SentValues s = new SentValues();
        assertTrue(s.send(K, 50, 40, 0));
        s.applied(K, 50);
        s.applied(K, 70); // another PC's value applies
        assertTrue(s.send(K, 50, 70, 2_000));
    }

    @Test
    void aValueThatNeverAppliedGoesStale() {
        SentValues s = new SentValues();
        assertTrue(s.send(K, 50, 40, 0));
        assertFalse(s.send(K, 50, 40, SentValues.STALE_NANOS));
        assertTrue(s.send(K, 50, 40, SentValues.STALE_NANOS + 1));
    }

    @Test
    void eachSettingAndTradableHasItsOwnKey() {
        SentValues s = new SentValues();
        assertTrue(s.send(K, 50, 40, 0));
        assertTrue(s.send(SentValues.key(Laws.BUY_LIMIT, 8), 50, 40, 0));
        assertTrue(s.send(SentValues.key(Laws.SELL_LIMIT, 7), 50, 40, 0));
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
