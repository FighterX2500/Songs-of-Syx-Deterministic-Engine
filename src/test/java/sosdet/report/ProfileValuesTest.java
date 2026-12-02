package sosdet.report;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A city report carries none of this PC's player profile's counts, so it hashes alike on every PC (SOSGSGMP co-op join). */
class ProfileValuesTest {

    @Test
    void vanillasAllTimeCountsAreTheProfilesAndTheGameCountsAreNot() {
        assertTrue(ProfileValues.isProfileCount("COUNT_ROOMS_BUILT_ALL_TIME"));
        assertTrue(ProfileValues.isProfileCount("COUNT_TIME_PLAYED_ALL_TIME"));
        assertFalse(ProfileValues.isProfileCount("COUNT_ROOMS_BUILT_GAME"));
        assertFalse(ProfileValues.isProfileCount("POP_TOTAL"));
        assertFalse(ProfileValues.isProfileCount(null));
    }
}
