package sosdet.report;

/**
 * The game values that are a PC's player profile's, not the game's: vanilla's all-time counts ({@code GCOUNTS}, keys
 * {@code COUNT_..._ALL_TIME}), which each PC reads from its own profile. A city report carries them as 0, so it and the
 * state hash are the same on every PC, whoever plays there (SOSGSGMP co-op: a newcomer's profile differed).
 */
public final class ProfileValues {

    private ProfileValues() {
    }

    /** Whether the game value of {@code key} is a count of this PC's player profile. */
    public static boolean isProfileCount(String key) {
        return key != null && key.startsWith("COUNT_") && key.endsWith("_ALL_TIME");
    }
}
