package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

import sosdet.DevEntry;

/** The class of every vanilla debug panel entry (plan 0024): unknown keys, the owner's exclusions, the table's shape. */
class DebugEntriesTest {

    private static final int[] PANELS = {DebugEntries.GENERAL, DebugEntries.WORLD_PANEL, DebugEntries.CITY_PANEL};

    @Test
    void aKeyTheTableDoesntKnowIsOffAndAnUnknownPlacerArmsItsTool() {
        assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.GENERAL, "another mod's cheat", false));
        assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.CITY_PANEL, "", false));
        assertFalse(DebugEntries.known(DebugEntries.WORLD_PANEL, "another mod's cheat", false));
        assertEquals(DebugEntries.PLACER, DebugEntries.classOf(DebugEntries.CITY_PANEL, "humanoids: anything", true));
        assertTrue(DebugEntries.known(DebugEntries.CITY_PANEL, "humanoids: anything", true));
        // a key is its panel's: the world panel's entry is unknown in the city panel
        assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.CITY_PANEL, "rebellion", false));
    }

    /** The owner's exclusions (2026-12-07), placers among them: refused whatever the button. */
    @Test
    void theOwnersExclusionsAreOff() {
        String[] general = {"crash", "reload assets", "battle threads pause", "battle threads unpause",
            "battle general pause", "battle general unpause", "video maker", "steam achieve", "steam achieve_all",
            "steam achieve_clear"};
        for (String k : general) {
            assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.GENERAL, k, false), k);
        }
        String[] battles = {"battle create", "battle assist", "battle laststand", "battle sally", "battle siege",
            "battle conquer"};
        for (String k : battles) {
            assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.WORLD_PANEL, k, true), k);
        }
        for (String k : new String[] {"regenerate settlement", "place division", "place division enemy"}) {
            assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.CITY_PANEL, k, true), k);
        }
    }

    @Test
    void familiesOfDataKeysAndPerHumanDuplicatesHaveTheirEntrysClass() {
        assertEquals(DebugEntries.WORLD, DebugEntries.classOf(DebugEntries.GENERAL, "king message test: human", false));
        assertEquals(DebugEntries.CITY, DebugEntries.classOf(DebugEntries.CITY_PANEL, "convert to: aminion", false));
        assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.CITY_PANEL, "convert to: ", false),
                "a prefix alone names no entry");
        assertEquals(DebugEntries.OFF, DebugEntries.classOf(DebugEntries.GENERAL, "convert to: aminion", false),
                "a family is its panel's");
        // every human's Player registers these; the panel keeps the first and the last, with an i
        for (String k : new String[] {"add credits", "add credits+"}) {
            assertEquals(DebugEntries.CITY, DebugEntries.classOf(DebugEntries.GENERAL, k, false), k);
            assertEquals(DebugEntries.CITY, DebugEntries.classOf(DebugEntries.GENERAL, k + "i", false), k + "i");
        }
        // its booster is read by the world part, so every PC adds it, for the human who clicked (rig run DBG1)
        assertEquals(DebugEntries.WORLD, DebugEntries.classOf(DebugEntries.GENERAL, "diplomacy + 10000", false));
        assertEquals(DebugEntries.WORLD, DebugEntries.classOf(DebugEntries.GENERAL, "diplomacy + 10000i", false));
        assertEquals(DebugEntries.CITY, DebugEntries.classOf(DebugEntries.CITY_PANEL, "happiness++happiness++i", false));
    }

    /** The panels' maps hold lowercased labels; a listed key with a capital letter would never match. */
    @Test
    void everyListedKeyIsLowercaseAndEveryClassIsAButtonsClass() {
        for (int p : PANELS) {
            for (Map.Entry<String, Integer> e : DebugEntries.listed(p).entrySet()) {
                assertEquals(e.getKey().toLowerCase(Locale.ROOT), e.getKey(), e.getKey());
                int c = e.getValue();
                assertTrue(c == DebugEntries.OFF || c == DebugEntries.LOCAL || c == DebugEntries.WORLD
                        || c == DebugEntries.CITY, e.getKey() + ": a placer's class comes from its button");
            }
        }
    }

    @Test
    void theFollowUpControlsAreTheCitysAndNothingElseIs() {
        assertEquals(DebugEntries.CITY, DebugEntries.followUpClass(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE,
                DebugEntries.EXPIRE));
        assertEquals(DebugEntries.CITY, DebugEntries.followUpClass(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE,
                DebugEntries.FORCE));
        assertEquals(DebugEntries.CITY, DebugEntries.followUpClass(DebugEntries.CITY_PANEL, DebugEntries.WEATHER,
                DebugEntries.SET));
        assertEquals(DebugEntries.OFF, DebugEntries.followUpClass(DebugEntries.CITY_PANEL, DebugEntries.EVENT_ENGINE,
                DebugEntries.EXPIRE));
        // the light test's slider sets the time of day every city's AI reads: every PC's alike
        assertEquals(DebugEntries.WORLD, DebugEntries.followUpClass(DebugEntries.GENERAL, DebugEntries.LIGHT_TEST,
                DebugEntries.SET));
        assertEquals(DebugEntries.LOCAL, DebugEntries.classOf(DebugEntries.GENERAL, DebugEntries.LIGHT_TEST, false));
        assertEquals(DebugEntries.OFF, DebugEntries.followUpClass(DebugEntries.GENERAL, DebugEntries.LIGHT_TEST,
                DebugEntries.EXPIRE));
        // the popups the entries open are this PC's screen only
        assertEquals(DebugEntries.LOCAL, DebugEntries.classOf(DebugEntries.GENERAL, DebugEntries.EVENT_ENGINE, false));
        assertEquals(DebugEntries.LOCAL, DebugEntries.classOf(DebugEntries.CITY_PANEL, DebugEntries.WEATHER, false));
    }

    /**
     * Only the owner's exclusions are off; the entries that once crashed or split (boosters a report has no slot for, the
     * light's time of day, the world's paths) are world commands, applied on every PC.
     */
    @Test
    void onlyTheOwnersExclusionsAreOffAndTheFixedEntriesAreWorldCommands() {
        java.util.Set<String> owners = java.util.Set.of("crash", "reload assets", "battle threads pause",
                "battle threads unpause", "battle general pause", "battle general unpause", "video maker", "steam achieve",
                "steam achieve_all", "steam achieve_clear", "battle create", "battle assist", "battle laststand",
                "battle sally", "battle siege", "battle conquer", "regenerate settlement", "place division",
                "place division enemy");
        for (int p : PANELS) {
            for (Map.Entry<String, Integer> e : DebugEntries.listed(p).entrySet()) {
                if (e.getValue() == DebugEntries.OFF) {
                    assertTrue(owners.contains(e.getKey()), e.getKey() + " is off but not one of the owner's exclusions");
                }
            }
        }
        for (String k : new String[] {"noble galore", "unlockrooms", "diplomacy + 10000"}) {
            assertEquals(DebugEntries.WORLD, DebugEntries.classOf(DebugEntries.GENERAL, k, false), k);
        }
        assertEquals(DebugEntries.WORLD, DebugEntries.classOf(DebugEntries.WORLD_PANEL, "generate paths", false));
    }

    /** A placer's placement goes by its panel: the world map's on every PC, the city's in the placer's city. */
    @Test
    void aPlacementIsAWorldOrCityCommandByItsPanelUnlessTheEntryIsOff() {
        assertEquals(DebugEntries.WORLD, DebugEntries.placeClass(DebugEntries.WORLD_PANEL, "armybig"));
        assertEquals(DebugEntries.CITY, DebugEntries.placeClass(DebugEntries.CITY_PANEL, "humanoids: anything"));
        assertEquals(DebugEntries.OFF, DebugEntries.placeClass(DebugEntries.WORLD_PANEL, "battle create"));
        assertEquals(DebugEntries.OFF, DebugEntries.placeClass(DebugEntries.CITY_PANEL, "place division"));
        assertEquals(DebugEntries.OFF, DebugEntries.placeClass(DebugEntries.GENERAL, "anything"));
        assertEquals(DebugEntries.OFF, DebugEntries.placeClass(DebugEntries.CITY_PANEL, "growth test"),
                "an action is no placer");
    }

    /** The API's constants are the table's: the mod reads DevEntry, the engine decides by DebugEntries. */
    @Test
    void theApisConstantsAreTheTables() {
        assertEquals(DebugEntries.GENERAL, DevEntry.GENERAL);
        assertEquals(DebugEntries.WORLD_PANEL, DevEntry.WORLD_PANEL);
        assertEquals(DebugEntries.CITY_PANEL, DevEntry.CITY_PANEL);
        assertEquals(DebugEntries.OFF, DevEntry.OFF);
        assertEquals(DebugEntries.LOCAL, DevEntry.LOCAL);
        assertEquals(DebugEntries.WORLD, DevEntry.WORLD);
        assertEquals(DebugEntries.CITY, DevEntry.CITY);
        assertEquals(DebugEntries.PLACER, DevEntry.ARMS_TOOL);
        for (int c = DebugEntries.OFF; c <= DebugEntries.PLACER; c++) {
            assertNotEquals("", DebugEntries.className(c));
        }
    }
}
