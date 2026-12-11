package sosdet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import game.VERSION;

/** {@code PBonusSetting.load}: when a save's difficulty mode adds its boosts again (game 71.44 campaigns on 71.94). */
class OldDifficultyModeTest {

    private static final int V71_44 = VERSION.version(71, 44);
    private static final int V71_94 = VERSION.version(71, 94);

    @Test
    void aModeWithoutSavedBoostsComesBack() {
        assertTrue(Hooks.oldDifficultyMode(0, "HARD", V71_44));
        assertTrue(Hooks.oldDifficultyMode(0, "HARD", V71_94));
    }

    @Test
    void a7144SaveGetsItsModeOnTopOfItsOwnBoosts() {
        assertTrue(Hooks.oldDifficultyMode(3, "HARD", V71_44));
    }

    @Test
    void a7194SaveAlreadyHoldsItsModesBoosts() {
        assertFalse(Hooks.oldDifficultyMode(3, "HARD", V71_94));
    }

    @Test
    void noModeAddsNothing() {
        assertFalse(Hooks.oldDifficultyMode(0, "", V71_44));
        assertFalse(Hooks.oldDifficultyMode(2, "", V71_94));
    }
}
