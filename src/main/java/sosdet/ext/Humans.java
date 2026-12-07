package sosdet.ext;

import sosdet.Engine;
import sosdet.Hooks;

/**
 * The human players of a game, for another mod's code (engine ADR 0004, ADR 0006). Each human is a {@code Player} in
 * its own slot of {@code FACTIONS}, the same slot on every PC; slot 0 is always a human. In a session's world part
 * {@code FACTIONS.player()} is the human the world works on now (the step's current human, the same on every PC);
 * everywhere else it is this PC's human. Code about every human runs once per human, in slot order, with that human
 * current ({@link #swap}). Without a session there is one human, slot 0, as in vanilla. Game thread only.
 */
public final class Humans {

    /** The most humans a game holds: the size of a value kept per human by {@link #index}. */
    public static final int MAX = Hooks.HUMANS_MAX;

    private Humans() {
    }

    /** True while a lockstep session runs; false in single player. */
    public static boolean session() {
        return Engine.active();
    }

    /** True inside a session's step, in its world part: world code that runs on every PC alike. */
    public static boolean inWorldPart() {
        return Hooks.reportRead();
    }

    /** True inside a session's step, in its city part (and its tail): this PC's city. */
    public static boolean inCityPart() {
        return Hooks.cityPart();
    }

    /** The human slots, in slot order: {0} without a session. A copy; {@link #count} and {@link #slot} allocate nothing. */
    public static int[] slots() {
        return Hooks.humanSlots().clone();
    }

    /** How many human slots the game has, retired ones included. */
    public static int count() {
        return Hooks.humanSlots().length;
    }

    /** The {@code k}-th human slot in slot order. */
    public static int slot(int k) {
        return Hooks.humanSlots()[k];
    }

    /** True for a removed human (it keeps its slot; nothing runs for it again). */
    public static boolean retired(int slot) {
        return Hooks.retired(slot);
    }

    /**
     * True for a removed or a frozen human: vanilla's per-human world updates run nothing for it, and neither should a
     * mod's. No allocation.
     */
    public static boolean dormant(int slot) {
        return Hooks.dormant(slot);
    }

    /**
     * The slot {@code FACTIONS.player()} is now: in a session's world part the current human, elsewhere this PC's human
     * (a viewed city's owner while this PC views it). 0 without a session.
     */
    public static int current() {
        return Hooks.humanNow();
    }

    /**
     * Makes the human in {@code slot} the world part's current human for a call into the game, and returns the one
     * before, to give back with a second call: {@code int before = Humans.swap(slot); try { ... } finally {
     * Humans.swap(before); }}. Nesting-safe. Outside the world part {@code FACTIONS.player()} doesn't follow it; without a
     * session nothing changes and it returns 0.
     */
    public static int swap(int slot) {
        return Hooks.currentHumanSwap(slot);
    }

    /**
     * The index of a value kept per human (0 to {@link #MAX} - 1): the human's place among the human slots, so slot 0 is
     * 0. For {@code faction}, a human's faction ({@code Player}); never this PC's place.
     */
    public static int index(Object faction) {
        return Hooks.humanIndex(faction);
    }

    /** {@link #index(Object)} of the human {@code FACTIONS.player()} is now ({@link #current}). */
    public static int index() {
        return Hooks.humanIndex();
    }

    /**
     * This PC's human: the one its player plays. 0 without a session; -1 in a session where the mod set no human for
     * this PC and several humans share it (test runs only).
     */
    public static int local() {
        return Engine.active() ? Hooks.localHuman() : 0;
    }
}
