package sosdet.ext;

import sosdet.hash.HashLog;

/**
 * The engine's extension API for other mods (engine ADR 0006, docs/modding.md): what another mod registers so that the
 * lockstep engine carries its player actions, its world state, its city-to-world crossings and the city values its
 * world code reads, without patching the engine or calling {@code sosdet.Hooks}.
 *
 * <p>A mod registers everything once per game process, before the first game is made: from its script's constructor
 * ({@code script.SCRIPT}), which the game runs when it scans the mods' jars. Registration after the first game is
 * refused. Every key is the mod's own name and the thing's name, joined by a dot (such as {@code "regions.setRecipe"}),
 * unique over every kind; letters, digits, '_' and '-', at most 64 characters.
 *
 * <p>Nothing here depends on the order mods register in: commands cross the network by key, and sections, report
 * values and crossings are laid out in key order.
 */
public final class Mods {

    /** The game process's registry: written while the mods' jars are scanned, read-only from the first game on. */
    private static final ModRegistry REGISTRY = new ModRegistry();

    private Mods() {
    }

    /**
     * A command whose action changes the world: every PC applies it at the step the host stamps, at the start of the
     * world part, with the issuing human current ({@code FACTIONS.player()} is that human there), as the engine's own
     * world commands.
     */
    public static ModCommand worldCommand(String key, ModCommand.Applier applier) {
        return REGISTRY.command(key, true, applier);
    }

    /**
     * A command whose action changes a city: it applies at the step the host stamps, at the step's start, wherever the
     * issuer's city runs (in own-city mode the issuer's PC and any PC viewing that city), as the engine's own city
     * commands.
     */
    public static ModCommand cityCommand(String key, ModCommand.Applier applier) {
        return REGISTRY.command(key, false, applier);
    }

    /**
     * A section of world state the mod keeps, saved in every game save (single player too), loaded with the game and
     * with every world-only load (a world resync, a view's thaw, hot-join), and part of the world state hash.
     */
    public static void section(String key, ModSection section) {
        REGISTRY.section(key, section);
    }

    /**
     * {@code size} city values per human that the mod's world code reads: the city part writes them into each city
     * report ({@code source}), and in a session's world part {@link ModReportValues#get} reads the human's report.
     */
    public static ModReportValues reportValues(String key, int size, ModReportValues.Source source) {
        return REGISTRY.reportValues(key, size, source);
    }

    /**
     * {@code size} counters a city adds to and the world takes, each amount exactly once on every PC ({@code applier}),
     * through saves, resyncs and views.
     */
    public static ModCrossing crossing(String key, int size, ModCrossing.Applier applier) {
        return REGISTRY.crossing(key, size, applier);
    }

    /** True once a key is registered, of any kind. */
    public static boolean registered(String key) {
        return REGISTRY.registered(key);
    }

    /** Mixes a value into a hash, as the engine's own state hash does: for {@link ModSection#hash}. No allocation. */
    public static long mix(long h, long v) {
        return HashLog.mix(h, v);
    }

    /** The registry. Engine use only: a mod registers through the calls above. */
    public static ModRegistry registry() {
        return REGISTRY;
    }
}
