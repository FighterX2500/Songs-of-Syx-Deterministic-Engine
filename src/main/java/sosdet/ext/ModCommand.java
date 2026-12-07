package sosdet.ext;

import java.util.Arrays;

import sosdet.Hooks;
import sosdet.ai.AiEntry;
import sosdet.ai.CmdReader;
import sosdet.ai.CmdWriter;

/**
 * A mod's player command ({@link Mods#worldCommand}, {@link Mods#cityCommand}): the mod's UI captures the player's
 * action, and every PC applies it at the step the host stamps, exactly once, as the issuing human. It crosses the
 * network as the engine's command {@link ModRegistry#WORLD_COMMAND} or {@link ModRegistry#CITY_COMMAND}, then its key,
 * then the arguments the mod wrote.
 *
 * <pre>
 * static final ModCommand SET_LEVEL = Mods.worldCommand("mymod.setLevel", r -&gt; {
 *     Region region = WORLD.REGIONS().getByIndex(r.i());
 *     int level = r.i();
 *     if (region == null || region.faction() != FACTIONS.player()) {
 *         return false; // re-check what the UI checked: skipped on every PC alike
 *     }
 *     setLevel(region, level);
 *     return true;
 * });
 *
 * // the UI's click:
 * if (SET_LEVEL.capture(SET_LEVEL.args().i(region.index()).i(level))) {
 *     return; // a session: every PC applies it at its step
 * }
 * setLevel(region, level); // single player: run it now
 * </pre>
 */
public final class ModCommand {

    /** Decodes the arguments and changes the game; returns false when the target is gone (skipped on every PC). */
    public interface Applier {
        /**
         * Inside the step, on every PC that applies it. {@code args} is past the key: read the arguments in the order
         * they were written; reading fewer or more fails.
         */
        boolean apply(CmdReader args);
    }

    private final String key;
    private final boolean world;
    /** The mod's newest object: a script constructed again replaces it. */
    private Applier applier;
    /** The payload's start: the engine's command id and the key. */
    private final byte[] header;

    ModCommand(String key, boolean world, Applier applier) {
        if (applier == null) {
            throw new IllegalArgumentException("SOSDET: mod command " + key + " has no applier");
        }
        this.key = key;
        this.world = world;
        this.applier = applier;
        this.header = new CmdWriter(world ? ModRegistry.WORLD_COMMAND : ModRegistry.CITY_COMMAND).s(key).bytes();
    }

    public String key() {
        return key;
    }

    /** True for a world command, false for a city command. */
    public boolean world() {
        return world;
    }

    /**
     * A new payload of this command, holding its header: add the arguments in the order the applier reads them
     * ({@code i}, {@code l}, {@code b}, {@code d}, {@code s}).
     */
    public CmdWriter args() {
        return new CmdWriter(world ? ModRegistry.WORLD_COMMAND : ModRegistry.CITY_COMMAND).s(key);
    }

    /**
     * This PC's player acts: true when the action was captured (in a session, outside the step), and the mod must not
     * run it now; every PC applies it at the step the host stamps. A player who only watches (a viewer, an eliminated
     * player) has it dropped, and it returns true as well. False outside a session, inside the step or while a game
     * loads: the mod runs the action itself, as in single player. Game thread only.
     */
    public boolean capture(CmdWriter args) {
        byte[] payload = args.bytes();
        if (payload.length < header.length || !Arrays.equals(payload, 0, header.length, header, 0, header.length)) {
            throw new IllegalArgumentException("SOSDET: arguments for mod command " + key + " must come from its args()");
        }
        if (!Hooks.ordersCapturing()) {
            return false;
        }
        Hooks.orderCapture(AiEntry.COMMAND, -1, payload);
        return true;
    }

    /**
     * True when a captured action would go to the log now: in a session, outside the step. For a UI that wants to know
     * before it builds the arguments.
     */
    public static boolean capturing() {
        return Hooks.ordersCapturing();
    }

    /**
     * While a command is being applied: true on the PC whose player gave it. Sounds, windows and camera moves happen
     * only there. Outside a session true: the action is this PC's player's own.
     */
    public static boolean issuedHere() {
        return !sosdet.Engine.active() || Hooks.issuedHere();
    }

    /** Applies one payload's arguments, after its key; false when the applier skipped it. */
    boolean apply(CmdReader args) {
        if (!applier().apply(args)) {
            return false;
        }
        args.end();
        return true;
    }

    /** A script constructed again registered the same key and shape: its object replaces the old one. */
    void replace(Applier applier) {
        if (applier == null) {
            throw new IllegalArgumentException("SOSDET: " + this + " has no applier");
        }
        this.applier = applier;
    }

    Applier applier() {
        return applier;
    }

    @Override
    public String toString() {
        return (world ? "mod world command " : "mod city command ") + key;
    }
}
