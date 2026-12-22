package sosdet;

import sosdet.ai.AiEntry;
import sosdet.ai.AiLog;
import sosdet.ai.AiMode;
import sosdet.ai.Commanders;
import java.nio.file.Path;
import java.util.List;

import sosdet.game.GameAi;
import sosdet.game.GameCarve;
import sosdet.game.GameHash;
import sosdet.game.GameHumans;
import sosdet.game.GameOwnCity;
import sosdet.game.GameResync;
import sosdet.game.GameWorldLoad;
import sosdet.game.GameWorldSetup;
import sosdet.game.OwnArmy;
import sosdet.game.cmd.HumanDeals;
import sosdet.game.cmd.Sieges;
import sosdet.game.deal.DealBook;
import sosdet.report.CityReport;
import sosdet.report.Field;
import sosdet.report.ReportMismatch;
import sosdet.hash.Desync;
import sosdet.hash.HashLog;
import sosdet.report.Shape;

/**
 * The engine's API for the mod and the test rig (requirements §3). The patched game calls {@link Hooks}.
 *
 * <p>Off by default: with no session, every hook gives the vanilla behaviour, so the mod changes
 * nothing until a session begins.
 */
public final class Engine {

    /** Length of one simulation step in game seconds. */
    public static final double STEP_SECONDS = StepClock.STEP_SECONDS;

    /**
     * The current session, or null. Static because the game calls its hooks statically. Approved by the
     * owner (2026-10-22, SOS-27) as the engine's only mutable static state. Reset at {@link #begin()},
     * on every load ({@link Hooks#loadBegin()}) and at {@link #end()}.
     */
    private static volatile Session session;
    /**
     * The last frame's game update time without a session (-1 before the first), so the timing evals can measure
     * vanilla the same way. Measurement only; the simulation never reads it. Approved by the owner (2026-10-23, SOS-37).
     */
    private static volatile long vanillaFrameUpdateNanos = -1;

    private Engine() {
    }

    /** Starts a session: fixed steps, split random streams, battle jobs in the step. It holds at step 0. */
    public static void begin() {
        if (session != null) {
            throw new IllegalStateException("SOSDET: a session is already running; end() it first");
        }
        session = new Session();
    }

    /** Ends the session; the game is vanilla again. */
    public static void end() {
        Session s = session;
        if (s != null) {
            s.paths.shutdown();
            s.team.shutdown();
        }
        session = null;
    }

    public static boolean active() {
        return session != null;
    }

    /** Debugging: what may hold the next step now, for a run that stopped. */
    public static String holdWhy() {
        Session s = required();
        long next = s.clock.step() + 1;
        return "step " + s.clock.step() + ": " + s.clock.limits() + ", log may run " + s.ai().mayRun(next) + ", world may run "
                + s.worldMayRun(next) + ", watch may run " + s.watchMayRun(next) + ", view holds " + s.viewHolds(next)
                + ", battle awaited " + (s.battle != null && s.battle.awaiting) + ", leaving " + s.battleLeaving
                + ", battle hold " + s.battleHold + " go " + s.battleGo;
    }

    /** The last step completed (0 before the first). */
    public static long step() {
        return required().clock.step();
    }

    /** Lets the simulation run up to and including this step, then hold (requirements §3). */
    public static void runUntil(long lastStep) {
        if (lastStep < 0) {
            throw new IllegalArgumentException("SOSDET: last step " + lastStep);
        }
        required().clock.runUntil(lastStep);
    }

    /** Lets the simulation run with no last step. */
    public static void runFreely() {
        required().clock.runUntil(StepClock.NO_LIMIT);
    }

    /** Holds the world map still in the city view, as a battle does (spec §4: battles pause the world). */
    public static void holdWorld(boolean held) {
        required().worldHeld = held;
    }

    /**
     * The seed of the simulation's random stream, which is reseeded every step from it and the step number. Every PC
     * uses the same; set it at step 0.
     */
    public static void seed(int seed) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: the seed is set before the run (step " + s.clock.step() + ")");
        }
        s.seed = seed;
    }

    /**
     * The speed every PC agreed on at the start (1x by default). It sets the step length: 1/60 s at 1x or slower,
     * 1/30 s below 2x, 1/16 s from 2x. Set it at step 0, the same on every PC; later the host's speed changes go through the log and
     * every PC switches at the stamped step. A PC's own game speed only sets its pace.
     */
    public static void speed(double agreed) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: the starting speed is set at step 0 (step " + s.clock.step() + ")");
        }
        s.clock.agreedSpeed(agreed);
        s.seenSpeed = agreed;
        s.pacer.wanted(agreed, System.nanoTime()); // the host player's speed, for the governor (SOS-42)
    }

    /** From the next load on, loading runs on the simulation stream seeded with this; 0 = vanilla loading. */
    public static void armLoadSeed(int seed) {
        required().loadSeed = seed;
    }

    /** Runs a battle's start (deploy) as step 0, inside the simulation (hook B12). */
    public static void atStepZero(Runnable start) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: step 0 is over (step " + s.clock.step() + ")");
        }
        s.streams.enter();
        s.streams.reseed(s.stepSeed(0));
        try {
            start.run();
        } finally {
            s.streams.leave();
        }
    }

    // ------------------------------------------------------------ resync: save and load at a step (B14)

    /**
     * Host, between steps: saves the game to {@code file} at the current step and returns the engine's own state at
     * that step (versioned bytes), then holds there. This PC's room plan is lifted out of the save (ADR 0003). Every PC, the host included, then loads both with
     * {@link #resyncLoad}: a freshly loaded game on every PC, so nothing the save leaves out can differ (owner,
     * 2026-10-22, after a host that ran on kept caches its reloaded peers rebuilt).
     */
    public static byte[] resyncSave(Path file) {
        Session s = required();
        refuseOwnCity(s, "resyncSave");
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a resync is saved between steps, not inside one");
        }
        long step = s.clock.step();
        boolean lift = !s.plans().lifted();
        if (lift) {
            s.plans().lift();
        }
        try {
            GameResync.save(file);
        } finally {
            if (lift) {
                s.plans().restore();
            }
        }
        s.clock.runUntil(step); // the host waits for its own load too
        return new Resync(step, s.seed, s.clock.agreedSpeed(), s.hashes.interval(), s.hashes.epoch() + 1,
                s.streams.drawsSinceLoad(), s.ai().resyncOut(), GameResync.capture()).toBytes();
    }

    /**
     * Every PC, the host included: loads the host's resync save and continues at its step, holding there until
     * {@link #runUntil}. Hashes from before the resync are no longer compared.
     * {@code afterSet} runs once the loaded game is set, before the engine restores what the save leaves out: it
     * opens the view the save needs (for a battle, {@code BattleState.setLoaded}).
     */
    public static void resyncLoad(Path file, byte[] state, Runnable afterSet) {
        Session s = required();
        refuseOwnCity(s, "resyncLoad");
        Resync r = Resync.fromBytes(state);
        if (r.hashInterval != s.hashes.interval()) {
            throw new IllegalStateException("SOSDET: the host hashes every " + r.hashInterval + " steps, this PC every "
                    + s.hashes.interval());
        }
        s.resync = r; // taken up when the load begins (Hooks.loadBegin)
        GameResync.load(file, afterSet, r.game);
    }

    /**
     * Host, own-city mode, between steps, held at a desync's hold step in a battle on the battle map: the battle saved
     * as it stands, and the engine's state at this step, for every PC's {@link #battleResyncLoad}, this PC's too (mod
     * spec §8 Desyncs; plan 0006 M3).
     */
    public static byte[] battleResyncSave(Path file) {
        Session s = required();
        if (s.battle == null || s.battle.awaiting) {
            throw new IllegalStateException("SOSDET: a battle resync with no battle running");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a resync is saved between steps, not inside one");
        }
        long step = s.clock.step();
        GameResync.save(file);
        s.clock.runUntil(step); // the host waits for its own load too
        return new Resync(step, s.seed, s.clock.agreedSpeed(), s.hashes.interval(), s.hashes.epoch() + 1,
                s.streams.drawsSinceLoad(), s.ai().resyncOut(), GameResync.captureLocal()).toBytes();
    }

    /** Every PC, at the hold step: loads the host's battle, which runs on from there on every PC alike. */
    public static void battleResyncLoad(Path file, byte[] state) {
        Session s = required();
        if (s.battle == null || s.battle.awaiting) {
            throw new IllegalStateException("SOSDET: a battle resync with no battle running");
        }
        Resync r = Resync.fromBytes(state);
        s.resync = r; // taken up when the load begins (Hooks.loadBegin)
        GameResync.loadLocal(file, GameResync.exiter(), r.game);
        s.endDesyncHold(r.step);
        s.clock.runUntil(r.step);
    }

    private static void refuseOwnCity(Session s, String call) {
        if (s.ownCity) {
            throw new IllegalStateException("SOSDET: " + call + " reloads the whole game, this PC's city too; in own-city"
                    + " mode use worldResyncSave and worldResyncLoad");
        }
    }

    // ------------------------------------------------------------ own city (ADR 0005 §1, §5, §6; SOS-38)

    /**
     * Own-city mode: this PC's city is its own, and only the world is lockstep. Its city commands apply on this PC
     * only, its city part draws from its own stream, its reports go out through {@link #reportsOut}, and the hash
     * compares the world, the report the world reads, and the world part's draws. Set it at step 0, on every PC,
     * after {@link #localPc}. Off by default: co-op, every PC runs the same city.
     */
    public static void ownCity() {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: own-city mode is set before the run (step " + s.clock.step() + ")");
        }
        s.ownCity = true;
        s.hashes.worldOnly(true);
        s.streams.traceWorldOnly = true;
    }

    /** Own-city mode: this PC's city reports taken since the last call, for the mod to send to every other PC. */
    public static byte[] reportsOut() {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: reportsOut in co-op; every PC takes the same reports itself");
        }
        return s.reportFeed.drain();
    }

    /**
     * Own-city mode: the world part reads PC {@code pc}'s city instead of this PC's own, from the reports that come in
     * through {@link #reportsIn}. The engine keeps the save's single player faction, so this is SOS-38's follower: a
     * PC whose own city differs runs the world from another PC's reports, and must get the same world. It waits at
     * each step for the report that step reads. Several cities in one world are the mod's work (plan 0002, decision 4).
     */
    public static void reportsFrom(int pc) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: reportsFrom needs own-city mode");
        }
        if (pc < 0 || pc == s.ai().localPc()) {
            throw new IllegalArgumentException("SOSDET: reports from PC " + pc + " (this PC is " + s.ai().localPc() + ")");
        }
        if (s.humans().length > 1) {
            throw new IllegalStateException("SOSDET: reportsFrom with " + s.humans().length + " humans; each PC runs its own"
                    + " human's city (ADR 0004)");
        }
        s.reportsFrom = pc;
    }

    /**
     * More of PC {@code pc}'s reports, in any pieces: its human's city (ADR 0004), or on a follower the source's. A
     * repeated report changes nothing. Feed them after the load.
     */
    public static void reportsIn(int pc, byte[] bytes) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: reportsIn in co-op; every PC takes the same reports itself");
        }
        if (s.reportsFrom >= 0 && pc != s.reportsFrom) {
            throw new IllegalArgumentException("SOSDET: reports from PC " + pc + ", the world reads PC " + s.reportsFrom
                    + "'s city");
        }
        if (pc < 0 || pc >= s.pcHumans.length) {
            throw new IllegalArgumentException("SOSDET: reports from PC " + pc + ", not 0 to " + (s.pcHumans.length - 1));
        }
        if (pc == s.ai().localPc()) {
            throw new IllegalArgumentException("SOSDET: reports from PC " + pc + ", this PC itself");
        }
        if (s.loading) {
            throw new IllegalStateException("SOSDET: reports from PC " + pc + " while the game loads; feed them after the load");
        }
        if (s.battle != null) {
            // the battle's loads clear the feeds: kept until this PC is back in its own city (plan 0006)
            s.heldReports.add(new Object[] {pc, bytes.clone()});
            return;
        }
        readReports(s, pc, bytes, -1);
    }

    /**
     * Another PC's report bytes into its feed; reports taken before {@code from} are dropped. A report built on other
     * game data is kept for {@link #reportMismatch} and nothing more is read: the world waits until the mod ends it.
     */
    private static void readReports(Session s, int pc, byte[] bytes, long from) {
        if (s.reportMismatch != null) {
            return;
        }
        for (byte[] r : s.feedIn(pc).read(bytes)) {
            CityReport c;
            try {
                c = CityReport.fromBytes(r, s.city().layout());
            } catch (ReportMismatch m) {
                s.reportMismatch = m.from(pc);
                return;
            }
            if (s.reportsFrom < 0 && c.faction != s.pcHumans[pc]) {
                throw new IllegalArgumentException("SOSDET: PC " + pc + " sent a city report of faction " + c.faction
                        + ", its human is slot " + s.pcHumans[pc]);
            }
            if (c.takenAt >= from) {
                s.reportReceived(c);
            }
        }
    }

    /**
     * Back in its own city after a battle: the reports that came in during it. Those taken before the return belong to
     * the cities before the battle, which the return's load replaced (plan 0006).
     */
    static void feedHeldReports(Session s) {
        java.util.List<Object[]> held = new java.util.ArrayList<>(s.heldReports);
        s.heldReports.clear();
        for (Object[] h : held) {
            readReports(s, (Integer) h[0], (byte[]) h[1], s.clock.step());
        }
    }

    // ------------------------------------------------------------ battles with own cities (plan 0006, SOS-61)

    /**
     * Runs {@code action} after every load of a whole game in this session: a battle's start and end, a resync. Each
     * such load builds a new game, without the per-update actions and windows the mod added to the old one; the action
     * adds them again. Game thread, outside the step.
     */
    public static void afterEachLoad(Runnable action) {
        required().afterLoads.add(action);
    }

    /**
     * Own-city mode, off by default: with it on, every PC holds before a step whose commands engage a battle on the
     * battle map, so the mod can save the campaign there, before the battle (mod spec §11, SOS-70). The mod lets the
     * step run with {@link #battleGo}.
     */
    public static void battleHold(boolean on) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: the hold before a battle is for own-city mode");
        }
        s.battleHold = on;
    }

    /**
     * With {@link #battleHold} on: the step a battle's Engage applies at while every PC holds before it, the same on
     * every PC; this PC's last step run is the one before it. -1 when there is none.
     */
    public static long battleAhead() {
        Session s = required();
        return s.battleAhead > s.clock.step() && s.battleAhead != s.battleGo ? s.battleAhead : -1;
    }

    /**
     * In a battle every PC runs (own-city mode), the step its victory or defeat panel's Close applies at, once the Close
     * is in this PC's log: every PC loads its world back there, ending the battle. -1 otherwise (SOS-169).
     */
    public static long battleEndAhead() {
        Session s = required();
        return s.battleEndAhead > s.clock.step() ? s.battleEndAhead : -1;
    }

    /** Every PC, between steps while it holds before an Engage: the step runs, and the battle begins as before. */
    public static void battleGo() {
        Session s = required();
        long ahead = battleAhead();
        if (ahead < 0) {
            throw new IllegalStateException("SOSDET: no battle ahead to let through at step " + s.clock.step());
        }
        s.battleGo = ahead;
    }

    /**
     * Own-city mode: the battle on the battle map, from its Engage step until every PC is back in its own city, or
     * null. While {@link OwnBattle#awaiting()}, every PC holds at {@link OwnBattle#step} until it has loaded the battle
     * PC's battle: the mod carries {@link #battleOut} from that PC to every PC's {@link #battleIn}.
     */
    public static OwnBattle battle() {
        return required().battle;
    }

    /** Once, as a battle between two humans' result prompt opens: who won and lost, and each side's losses; else null. */
    public static BattleOutcome battleOutcomeTake() {
        Session s = required();
        BattleOutcome o = s.battleOutcome;
        s.battleOutcome = null;
        return o;
    }

    /**
     * Between steps, on the battle PC (its human's): the battle it generated at Engage, as save bytes for every PC's
     * {@link #battleIn}, once; null on every other PC, before Engage, and after the first call.
     */
    /**
     * The folder for this session's working saves: the battles' ({@code __battle}, {@code __beforeBattle}) and the
     * views' ({@code __view}, {@code __beforeView}, {@code __viewReload}). Created if missing. Without this call they
     * stay in the game's saves folder, where vanilla keeps its battle saves (SOS-155).
     */
    public static void workFolder(Path dir) {
        Session s = required();
        if (dir == null) {
            throw new IllegalArgumentException("SOSDET: no folder for the working saves");
        }
        try {
            java.nio.file.Files.createDirectories(dir);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("SOSDET: can't make the working saves' folder " + dir, e);
        }
        s.workFolder = dir;
    }

    /** Own-city mode: battles against NPC armies run on their human's PC only, the world running on (SOS-93). */
    public static void localBattles(boolean on) {
        required().localBattles = on;
    }

    /** The local battle of the human in {@code slot}, or null (SOS-93). */
    public static LocalBattle localBattle(int slot) {
        return required().locals[slot];
    }

    /** How many messages the last local battle's load back kept on this PC; for the rig. */
    public static int localMessagesBack() {
        return required().localMessagesBack;
    }

    /** True from a local battle's Engage until its human has thawed: campaign saves wait (spec §8). */
    public static boolean localBattleRunning() {
        for (LocalBattle b : required().locals) {
            if (b != null) {
                return true;
            }
        }
        return false;
    }

    public static byte[] battleOut() {
        Session s = required();
        OwnBattle b = s.battle;
        if (b == null || !b.awaiting || b.sent || b.pc != s.ai().localPc() || s.streams.inStep()) {
            return null;
        }
        b.sent = true;
        return sosdet.game.cmd.MapBattles.battleSave();
    }

    /**
     * Every PC, the battle PC too, between steps at the Engage step: loads the battle PC's battle, as Restart reloads a
     * battle (SOS-41). The session goes on at this step with the battle running on every PC alike.
     */
    public static void battleIn(byte[] bytes) {
        Session s = required();
        OwnBattle b = s.battle;
        if (b == null || !b.awaiting) {
            throw new IllegalStateException("SOSDET: a battle save with no battle awaiting one");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a battle is loaded between steps, not inside one");
        }
        if (s.clock.step() != b.step) {
            throw new IllegalStateException("SOSDET: the battle of step " + b.step + " loaded at step " + s.clock.step());
        }
        s.battleLeaving = true; // the load goes on at this step, as a battle's restart does
        s.battleLoading = true;
        try {
            sosdet.game.cmd.MapBattles.loadBattle(bytes);
        } finally {
            s.battleLoading = false;
        }
    }

    // ------------------------------------------------------------ city views (plan 0013, SOS-82)

    /**
     * Host, own-city mode, between steps: the human in {@code viewer} views {@code owner}'s city (mod spec §10). A view
     * entry in the log applies at its stamped step on every PC; the viewer freezes at the next report step, F. There
     * every PC cancels the view alike when it can't start ({@link View#reason}); otherwise the owner's PC holds after F
     * until the mod takes {@link #viewOut}, and the viewer's PC holds after F until the mod gives it to
     * {@link #viewIn}. No PC waits for the viewer's reports or its pace while it views. The mod asks the owner first.
     */
    public static void viewBegin(int viewer, int owner) {
        Session s = required();
        if (!s.ownCity || s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host starts a view, in own-city mode (mode " + s.ai().mode() + ")");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a view is started between steps, not inside one");
        }
        if (viewer == owner || !s.isHuman(viewer) || !s.isHuman(owner)) {
            throw new IllegalArgumentException("SOSDET: human " + viewer + " can't view human " + owner + "'s city");
        }
        View v = s.views[viewer];
        if (v != null && v.state != View.CANCELLED && v.state != View.ENDED) {
            throw new IllegalStateException("SOSDET: human " + viewer + " has a view already: " + v);
        }
        s.ai().captureView(AiEntry.ints(viewer, owner, s.pcOf(owner)));
    }

    /** Host, between steps: the viewer closes the view of the human in {@code viewer} ({@link #viewEnd(int, int)}). */
    public static void viewEnd(int viewer) {
        viewEnd(viewer, View.CLOSED);
    }

    /**
     * Host, between steps: the view of the human in {@code viewer} ends, for {@code why}: {@link View#CLOSED}, or a
     * limit the viewer's PC hit ({@link #viewLimit}: {@link View#NOT_CAUGHT_UP}, {@link View#FELL_BEHIND}), or
     * {@link View#DESYNC}. An end entry in the log applies at its stamped step on every PC, with its reason
     * ({@link View#why}, {@link View#reason}), and the viewer thaws at the next report step: its PC loads its own city
     * back just before, and every PC reads its reports again from there. A view not yet frozen is cancelled instead.
     */
    public static void viewEnd(int viewer, int why) {
        Session s = required();
        if (s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host ends a view (mode " + s.ai().mode() + ")");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a view is ended between steps, not inside one");
        }
        if ((why < View.CLOSED || why > View.LAST_ASKED) && why != View.RETREAT) {
            throw new IllegalArgumentException("SOSDET: a view's end for reason " + why + ", not " + View.CLOSED
                    + " to " + View.LAST_ASKED);
        }
        s.ai().captureView(AiEntry.ints(viewer, -1, why));
    }

    /**
     * The viewer's PC, between steps: the limit it hit ({@link View#NOT_CAUGHT_UP}: not caught up with the owner's city
     * a minute after the view load; {@link View#FELL_BEHIND}: more than 60 steps behind the host for a minute after
     * that), for the mod to send to the host's {@link #viewEnd(int, int)}; {@link View#OPEN} while none is hit, and
     * once the view's end is in the log. Measured on this PC's clock (mod spec §10, plan 0013 M2).
     */
    public static int viewLimit() {
        Session s = required();
        View v = s.viewing();
        return v == null || v.thaw >= 0 ? View.OPEN : s.viewLimit.hit();
    }

    /** The viewer's PC: seconds from its view load to catching up with the owner's city (playtest log), or -1. */
    public static double viewCaughtUpSeconds() {
        return required().viewLimit.caughtUpSeconds();
    }

    /**
     * Test tooling (the rig's {@code --view-limits}): other limits than the spec's minute and 60 steps, so a short run
     * reaches each one. Never called by the mod.
     */
    public static void viewLimits(double catchUpSeconds, double behindSeconds, int behindSteps) {
        required().viewLimit.limits(catchUpSeconds, behindSeconds, behindSteps);
    }

    /** This PC's view as the viewer while it runs the owner's city, or null: its own city is the one it runs. */
    public static View viewing() {
        return required().viewing();
    }

    /**
     * Host, between steps: why a view of {@code owner}'s city by the human in {@code viewer} would be cancelled if it
     * began now, as a sentence for the player, or null when it wouldn't: the mod refuses such a request at once (mod
     * spec §10). A view of that viewer not over yet refuses too.
     */
    public static String viewRefusal(int viewer, int owner) {
        Session s = required();
        if (!s.ownCity) {
            return "Views need own-city mode.";
        }
        if (viewer < 0 || viewer >= Session.SLOTS || owner < 0 || owner >= Session.SLOTS) {
            return "That city can't be viewed.";
        }
        View v = s.views[viewer];
        if (v != null && v.state != View.CANCELLED && v.state != View.ENDED) {
            return "You are viewing a city already.";
        }
        View o = s.views[owner];
        if (o != null && o.state == View.SCHEDULED) {
            return "Its player is about to view another city.";
        }
        return s.viewRefusal(viewer, owner, null);
    }

    /** The view of the human in {@code viewer}, the same on every PC: scheduled, loading, running or cancelled; or null. */
    public static View view(int viewer) {
        return required().views[viewer];
    }

    /**
     * The owner's PC, between steps at a view's freeze step: saves its game and returns it with its city's engine state,
     * for the mod to send to the {@link #viewIn} of every viewer who freezes at this step, as all of an assault's do, and
     * to the {@link #viewRejoin} of every viewer of this city whose {@link View#rejoinAt} is this step; then this PC runs
     * on. One save and one load for them all: a viewer that didn't load it would run another city (SOS-151). Null when
     * no view waits for its save. After a restart the players voted for, the same goes to every viewer whose
     * {@link View#rejoinAt} is the restart's step, once this PC has loaded the battle's start (SOS-231).
     */
    public static byte[] viewOut() {
        Session s = required();
        if (s.streams.inStep()) {
            return null;
        }
        if (s.restartOut >= 0) {
            return s.restartViewOut();
        }
        for (View v : s.views) {
            if (v == null || !v.frozen() || v.owner != s.localHuman || v.sent || s.clock.step() != v.freeze) {
                continue;
            }
            byte[] save = sosdet.game.GameView.saveForView();
            byte[] state = ViewCity.cityState(s);
            double[] moves = GameWorldLoad.unsaved();
            byte[] battle = v.battle ? sosdet.game.GameResync.captureLocal() : new byte[0];
            for (View o : s.views) {
                if (o != null && o.owner == v.owner && o.freeze == v.freeze && o.frozen()) {
                    o.sent = true;
                    if (o.battle) {
                        s.tape.watch(o.viewer); // every view that loads the battle at this step gets its tape (SOS-160)
                    }
                }
            }
            // the owner loads its save too: two PCs that load one save run its city alike, a loaded and an unloaded
            // game don't (plan 0013, rig run V82D)
            s.viewLoadStart(state, moves, v.viewer);
            if (v.battle) {
                sosdet.game.GameView.loadSavedBattle(sosdet.game.GameResync.exiter(), battle);
            } else {
                sosdet.game.GameView.loadSaved();
            }
            return ViewCity.toBytes(v.freeze, state, moves, battle, save);
        }
        return null;
    }

    /**
     * The viewer's PC, between steps at its view's freeze step: saves its own game and keeps its city's engine state,
     * then loads the owner's city from {@link #viewOut}'s bytes. The load keeps the session; from then on this PC runs
     * the owner's city, in step with the owner's, and its player only watches.
     *
     * <p>A room plan the viewer was still drawing (the placer's, never built) is gone: no save holds it, and the load
     * resets the placer, so the own city that comes back at the thaw has none (plan 0013 M2).
     */
    public static void viewIn(byte[] bytes) {
        Session s = required();
        View v = s.views[s.localHuman];
        if (v == null || v.state != View.LOADING) {
            throw new IllegalStateException("SOSDET: a view's city with no view loading on this PC (" + v + ")");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a view's city is loaded between steps, not inside one");
        }
        ViewCity c = ViewCity.fromBytes(bytes);
        if (c.step != v.freeze || s.clock.step() != v.freeze) {
            throw new IllegalStateException("SOSDET: the city of step " + c.step + " for the view from step " + v.freeze
                    + ", loaded at step " + s.clock.step());
        }
        sosdet.game.GameView.saveOwn();
        s.ownCityState = ViewCity.cityState(s);
        s.ai().watchOnly(true);
        s.viewLoadStart(c.state, c.moves, s.localHuman);
        if (v.battle) {
            s.tape.clear();
            s.viewLimit.battle(s.watchBehindSteps());
            sosdet.game.GameView.loadViewBattle(c.save, c.battle);
        } else {
            sosdet.game.GameView.loadView(c.save);
        }
    }

    /**
     * The viewer's PC, between steps: true while its running view holds at its {@link View#rejoinAt} step for the owner's
     * save from there, which goes to {@link #viewRejoin} (SOS-151).
     */
    public static boolean viewRejoinDue() {
        Session s = Engine.session();
        return s != null && s.viewRejoinDue();
    }

    /**
     * The viewer's PC, between steps at its view's {@link View#rejoinAt} step: another player's view of the same city or
     * battle froze there and the owner reloaded its game, so this PC loads the same {@link #viewOut} bytes as that
     * viewer does. Unlike {@link #viewIn}, this PC's own city stays as saved at its own freeze, with its engine state and
     * the transactions it waits for; the view's hashes go on, and so does a battle's tape.
     */
    public static void viewRejoin(byte[] bytes) {
        Session s = required();
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a view's city is loaded again between steps, not inside one");
        }
        ViewCity c = ViewCity.fromBytes(bytes);
        s.viewRejoinStart(c);
        if (s.views[s.localHuman].battle) {
            sosdet.game.GameView.loadViewBattle(c.save, c.battle);
        } else {
            sosdet.game.GameView.loadView(c.save);
        }
    }

    /**
     * Test tooling, for the rig's state dumps only (never the mod): between steps, this PC saves its own game and loads
     * it back as a PC outside a view does, keeping the session, and runs {@code loaded} once it is set, before any
     * step; {@link #viewLoading()} is true until then. It found what a load resets (SOS-82, plan 0013 §3).
     */
    public static void reloadOwnForDebug(Runnable loaded) {
        Session s = required();
        if (s.streams.inStep() || s.viewLoading) {
            throw new IllegalStateException("SOSDET: a debug reload is between steps, with no other view load running");
        }
        s.viewLoadDone = loaded;
        s.viewLoadStart(ViewCity.cityState(s), GameWorldLoad.unsaved(), -1);
        sosdet.game.GameView.reloadOwn();
    }

    /**
     * Test tooling, for the rig's state dumps only (never the mod): runs {@code r} once, between steps, right before
     * step {@code step} + 1 begins (SOS-82).
     */
    public static void debugAt(long step, Runnable r) {
        Session s = required();
        s.debugAtStep = step;
        s.debugAt = r;
    }

    /** True while a view load runs on this PC: the owner's save, the viewer's, or this PC's own. */
    public static boolean viewLoading() {
        Session s = Engine.session();
        return s != null && s.viewLoading;
    }

    /**
     * How long this PC's last view load took, in ms, its own save included for a PC outside the view: the pause a
     * view's opening or closing costs it (playtest log).
     */
    /** Debugging: the local battle's extra rounds this PC has run; the rig shows them to prove the battle's speed. */
    public static long localRoundsRun() {
        return required().localRoundsRun;
    }

    public static double lastViewLoadMs() {
        return required().lastViewLoadMs;
    }

    /** The owner's PC: its city's view hashes for the viewer in {@code viewer} since the last call, for that viewer. */
    public static byte[] viewHashOut(int viewer) {
        HashLog h = required().viewHashes[viewer];
        return h == null ? new byte[0] : h.out();
    }

    /**
     * The viewer's PC: more of the owner's view hashes, in any pieces; each is compared as this PC reaches its step.
     * Hashes that come in after the view stopped hashing (its end, a battle) are dropped.
     */
    public static void viewHashIn(byte[] bytes) {
        Session s = required();
        View v = s.views[s.localHuman];
        if (v == null) {
            throw new IllegalStateException("SOSDET: view hashes with no view of this PC's human");
        }
        HashLog h = s.viewHashes[s.localHuman];
        if (h != null) {
            h.in(v.ownerPc, bytes);
        }
    }

    /** The battle's PC: its tape for the watcher in {@code viewer} since the last call, for that watcher; may be empty. */
    public static byte[] viewTapeOut(int viewer) {
        return required().tape.out(viewer);
    }

    /** The watcher's PC: more of the battle's tape, in order; each step runs when this PC reaches it (SOS-109). */
    public static void viewTapeIn(byte[] bytes) {
        Session s = required();
        View v = s.views[s.localHuman];
        if (v == null) {
            throw new IllegalStateException("SOSDET: a battle's tape with no view of this PC's human");
        }
        s.tape.in(bytes);
    }

    /** The viewer's PC: the first difference between its copy of the viewed city and the owner's city, or null. */
    public static Desync viewDesync() {
        Session s = required();
        HashLog h = s.viewHashes[s.localHuman];
        return h == null ? null : h.desync();
    }

    /**
     * The viewer's PC: the report of {@link #viewDesync}, with the divisions this PC hashed at that step, for the log;
     * null while the copy matches. Its clock line is the world's, not the view's (SOS-222).
     */
    public static String viewDesyncReport() {
        Session s = required();
        Desync d = viewDesync();
        return d == null ? null : d.report(s.source(), List.of(), List.of());
    }

    /**
     * Debugging (SOS-222): the divisions' fields this PC hashed at {@code step}, one division a line, or "(not kept)"
     * once newer hashes took its place. The same lines from a view's owner and viewer show what differs.
     */
    public static String hashedDivisions(long step) {
        return required().source().describeDivisions(step);
    }

    /** The steps between two state hashes, and between two view hashes. */
    public static int hashInterval() {
        return required().hashes.interval();
    }

    /** The viewer's PC: the view hashes compared so far with the owner's. */
    public static long viewHashesCompared() {
        Session s = required();
        HashLog h = s.viewHashes[s.localHuman];
        return h == null ? 0 : h.compared();
    }

    /** How many steps this PC is behind the host's last confirmed step, or the host behind the world it leads as a watcher. */
    public static long behindHost() {
        Session s = required();
        return s.ai().mode() == AiMode.PEER ? Math.max(0, s.ai().confirmed() - s.clock.step()) : s.watchBehind();
    }

    /**
     * Host, own-city mode, between steps: saves the world's sections to {@code file} for a world resync at the
     * current step ({@link GameWorldLoad#save}), and
     * returns the engine's world state at that step, with the world's state no save holds ({@link GameWorldLoad#unsaved()},
     * SOS-183); then holds there. Every PC, the host included, then loads it with
     * {@link #worldResyncLoad}: only the world reloads, and every city goes on.
     */
    public static byte[] worldResyncSave(Path file) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: a world resync is for own-city mode; co-op uses resyncSave");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a world resync is saved between steps, not inside one");
        }
        for (boolean removing : s.removing) {
            if (removing) {
                throw new IllegalStateException("SOSDET: a world resync waits until the human being removed is retired (SOS-66)");
            }
        }
        long step = s.clock.step();
        double[] unsaved = GameWorldLoad.unsaved();
        GameWorldLoad.save(file);
        s.clock.runUntil(step); // the host waits for its own load too
        int[] slots = s.humans();
        byte[][] ledgers = new byte[slots.length][];
        for (int i = 0; i < slots.length; i++) {
            ledgers[i] = s.reports(slots[i]).ledgerOut(); // every PC's world keeps every human's ledger (SOS-52)
        }
        return new WorldResync(step, s.hashes.epoch() + 1, s.streams.worldDraws(), slots, ledgers, unsaved).toBytes();
    }

    /**
     * Every PC, the host included, between steps at the resync step: loads the world's sections of the host's save
     * ({@link GameWorldLoad#KEYS}) into the running game, keeping this PC's city, puts back the host's world state no
     * save holds, as a view's load does (a PC whose courts' days or peace times had split kept them through every resync,
     * playtest 2026-11-10, SOS-183), and continues with the host's world state, holding until {@link #runUntil}. Hashes
     * from before the resync are no longer compared.
     */
    public static void worldResyncLoad(Path file, byte[] state) {
        Session s = required();
        WorldResync r = WorldResync.fromBytes(state);
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a world resync is loaded between steps, not inside one");
        }
        if (s.clock.step() != r.step) {
            throw new IllegalStateException("SOSDET: a world resync for step " + r.step + " loaded at step " + s.clock.step());
        }
        if (!java.util.Arrays.equals(r.slots, s.humans())) {
            throw new IllegalStateException("SOSDET: a world resync of human slots " + java.util.Arrays.toString(r.slots)
                    + " loaded in a game of slots " + java.util.Arrays.toString(s.humans()));
        }
        if (!s.spectating() && s.reports(s.localHuman).current() == null) { // a spectator's PC sends no reports
            throw new IllegalStateException("SOSDET: a world resync at step " + r.step + ", before the first city report:"
                    + " the load counts the soldiers away from it");
        }
        Path scratch;
        try {
            scratch = java.nio.file.Files.createTempFile("sosdet-city", ".bin");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no scratch file for the city's part of the player faction", e);
        }
        s.worldLoading = true;
        try {
            GameWorldLoad.load(file, scratch);
        } finally {
            s.worldLoading = false;
        }
        s.worldLoads++;
        GameWorldLoad.unsaved(r.unsaved);
        s.streams.worldDraws(r.worldDraws);
        for (int slot : r.slots) {
            s.reports(slot).ledgerIn(r.ledger(slot));
        }
        s.hashes.rewind(r.step, r.hashEpoch);
        s.ringsCut(r.step);
        s.endDesyncHold(r.step);
        s.clock.runUntil(r.step);
    }

    // ------------------------------------------------------------ the AI general (requirements §3)

    /** The general runs inside every step: deterministic with no log, for single-PC replays and tests. */
    public static void aiInStep() {
        setAi(AiLog.inStep());
    }

    /**
     * This PC is the host (the default, with start ID 0): the general runs on its own thread, and its changes go into
     * the AI log, applied by every PC at step N + 30. Set it before the battle save loads or deploys (that starts the
     * general's thread). {@code startId} names the start state; peers refuse a log made from another.
     */
    public static void aiHost(long startId) {
        setAi(AiLog.host(startId, new GameAi()));
    }

    /** This PC is a peer: the general is off, and the host's AI log (see {@link #aiLogIn}) is applied instead. */
    public static void aiPeer(long startId) {
        setAi(AiLog.peer(startId, new GameAi()));
    }

    public static AiMode aiMode() {
        return required().ai().mode();
    }

    /** Host: the AI log written since the last call, for the mod to send to every peer. */
    public static byte[] aiLogOut() {
        return required().ai().logOut();
    }

    // ------------------------------------------------------------ world setup (SOS-55, plan 0005)

    /**
     * Setup: why a human can't start at {@code tx, ty}, as {@code WorldGen.playerX/playerY} (the terrain, or closer than
     * {@link HumanStart#MIN_DISTANCE} tiles to one of the other humans' locations), or null. Every PC's location picker
     * asks it; needs a game with its terrain generated, no session.
     */
    public static String locationProblem(int tx, int ty, int[] otherTx, int[] otherTy) {
        String p = GameWorldSetup.terrainProblem(tx, ty);
        return p != null ? p : HumanStart.tooClose(tx, ty, otherTx, otherTy);
    }

    /**
     * Setup, on the one PC that builds the world (owner, 2026-10-25): the confirmed terrain becomes a world with a
     * capital at each human's location, NPC countries and routes around them as vanilla makes them, and this PC's city
     * at {@code humans[0]}'s capital. {@code humans[0]} is slot 0, this PC's; the others take slots 1 to N-1 in order.
     * Then this PC saves, and every PC, this one too, loads that save before step 0.
     */
    public static void buildWorld(HumanStart[] humans) {
        String p = HumanStart.problem(humans);
        if (p != null) {
            throw new IllegalArgumentException("SOSDET: " + p);
        }
        GameWorldSetup.build(humans);
    }

    /**
     * Setup by carving (SOS-187, SOSGSGMP docs/archive/hot-join.md §4), step 1, on the one PC that builds the world: the whole
     * world as vanilla makes it for one player, around a stand-in capital for the host that vanilla's generator places
     * (SOS-214; {@code host} gives the race and name, its spot must be none), with NPC slots 1 to {@code humans} - 1 kept
     * free. Then this PC saves, every PC loads that save, and every player, the host too, picks a spot on its map
     * ({@link #carveProblem}). No session.
     */
    public static void buildWorldForCarving(HumanStart host, int humans) {
        GameWorldSetup.buildForCarving(host, humans);
    }

    /**
     * Setup by carving, step 2, on the PC that built the world: {@code humans[1..]} each get a city-state carved at their
     * spot, in slots 0 to N - 1 in order ({@link #carve}'s links and split rule); a spot an earlier carve made unfit moves
     * to the nearest that fits, at most 3 tiles. {@code humans[0]} is the host: their capital moves from step 1's stand-in,
     * which becomes a neutral NPC state, and their city is made at it (SOS-214). Then this PC saves, and
     * every PC loads that save before step 0, as after {@link #buildWorld}. Returns a line per human for the log. No
     * session.
     */
    public static String carveHumans(HumanStart[] humans) {
        return GameWorldSetup.carveHumans(humans);
    }

    /**
     * Hot-join (SOSGSGMP docs/archive/hot-join.md §5): the slot a new human would take, the first free NPC slot above the
     * last human's, or -1 when the map has none (a join is impossible). Any PC with a world loaded.
     */
    public static int joinSlot() {
        return sosdet.game.GameHumans.get().joinSlot();
    }

    /**
     * Hot-join, on a loaded world with its humans: {@code human} gets a city-state carved at its spot (the nearest that
     * fits, at most 3 tiles off) in {@link #joinSlot}'s slot, with {@code credits} (the campaign's starting value, not
     * this PC's). Every PC does it at the same point of the same world: in a session, between steps, after a load (a
     * load with no session isn't seeded, and the copies of rig run AH1 differed). Then this PC saves and loads the game
     * before the session runs on. Returns a line for the log.
     */
    public static String addHuman(HumanStart human, double credits) {
        Session s = session;
        if (s != null) {
            outsideStep("addHuman");
            s.editingWorld = true; // the new human's and NPC's setters are hooked: no player's commands
        }
        try {
            return seeded(s, () -> GameWorldSetup.addHuman(human, credits));
        } finally {
            if (s != null) {
                s.editingWorld = false;
            }
        }
    }

    /**
     * Rejoin after a hot-join (SOS-204), on the returning PC only, in its session between steps, right after its freeze
     * save loaded and before {@link #rejoinLoad}: the human slots of {@code hostSlots} (every human in the host's game,
     * removed ones too) this game lacks become stand-in humans, which the host's world replaces. Then this PC saves and
     * loads the game, as after {@link #addHuman}, before the world loads. Returns a line for the log, empty when no slot
     * was missing.
     */
    public static String addMissingHumans(int[] hostSlots) {
        Session s = required();
        outsideStep("addMissingHumans");
        s.editingWorld = true; // the stand-ins' setters are hooked: no player's commands
        try {
            return seeded(s, () -> GameWorldSetup.addMissingHumans(hostSlots));
        } finally {
            s.editingWorld = false;
        }
    }

    /**
     * Runs a world edit on vanilla's generator seeded from the world's carve layout and the step, so every PC that loaded
     * the same world draws the same: between steps, and with no session, the game's draws are otherwise each PC's own
     * (a break-away NPC's court and stocks differed on every copy in rig run CE1, SOS-189).
     */
    private static <T> T seeded(Session s, java.util.function.Supplier<T> edit) {
        long m = (GameCarve.layoutDigest() ^ (s == null ? 0 : step())) * 0x9E3779B97F4A7C15L;
        snake2d.util.rnd.RND.setSeed((int) (m ^ (m >>> 32)));
        if (s == null) {
            sosdet.game.GameNames.align(); // a new state's names, the same on every PC (SOS-190)
            return edit.get();
        }
        s.streams.enter(); // the edit's draws come from that generator, as a load's do (Hooks.loadBegin)
        try {
            sosdet.game.GameNames.align();
            return edit.get();
        } finally {
            s.streams.leave();
        }
    }

    /** Setup: this PC's player's banner, as {@link HumanStart} carries it to the PC that builds the world. */
    public static byte[] bannerBytes() {
        return GameWorldSetup.bannerBytes();
    }

    /**
     * Setup: a banner as {@link #bannerBytes} gives it, loaded into {@code into}, for drawing another player's banner
     * before their faction exists (SOSGSGMP: the setup's spots). Game thread, outside the step.
     */
    public static void loadBanner(byte[] banner, game.faction.FBanner into) {
        outsideStep("loadBanner");
        if (banner == null || into == null) {
            throw new IllegalArgumentException("SOSDET: loadBanner of banner " + (banner == null ? "null" : banner.length + " bytes")
                    + " into " + into);
        }
        GameWorldSetup.loadBanner(banner, into);
    }

    /**
     * Setup: per title index, the number of races this PC's profile earned the title with, for {@link HumanStart}'s titles
     * (mod spec §5 Titles). Game thread, outside the step.
     */
    public static int[] titleRaces() {
        outsideStep("titleRaces");
        return sosdet.game.GameTitles.localRaces();
    }

    /** The titles the human in {@code slot} holds, as title indices (mod spec §5 Titles). Game thread, outside the step. */
    public static int[] heldTitles(int slot) {
        outsideStep("heldTitles");
        return sosdet.game.GameTitles.held(slot);
    }

    /** For each of {@link #heldTitles}, the races it counts in this world. Game thread, outside the step. */
    public static int[] heldTitleRaces(int slot) {
        outsideStep("heldTitleRaces");
        return sosdet.game.GameTitles.heldRaces(slot);
    }

    /**
     * Why a city-state can't be carved with its centre at {@code tx, ty} (SOSGSGMP docs/archive/hot-join.md §3.1), or null:
     * the terrain; the map's edge beside it; a town or a human's capital closer than 6 tiles (SOS-199); an army on the
     * square; a siege; a region it would cut in two, or whose road it would cut off from its town; no free region; no
     * road to a town it touches. Any PC, between steps.
     */
    public static String carveProblem(int tx, int ty) {
        outsideStep("carveProblem");
        return GameCarve.problem(tx, ty);
    }

    /**
     * The regions a city-state carved with its centre at {@code tx, ty} would get a road link to, by index, in index
     * order: each region the square's sides touch (SOS-213, for the settling's notice). Any PC, between steps.
     */
    public static int[] carveLinks(int tx, int ty) {
        outsideStep("carveLinks");
        return GameCarve.links(tx, ty);
    }

    /**
     * Setup by carving, before the others are carved (SOS-187): why a human can't settle with its centre at
     * {@code tx, ty}: {@link #carveProblem}, then 6 tiles from the other humans' spots not carved yet, by the rule a
     * classic setup's locations follow ({@link #locationProblem}); null when it can. Any PC, no session needed.
     */
    public static String settleProblem(int tx, int ty, int[] otherTx, int[] otherTy) {
        String p = carveProblem(tx, ty);
        return p != null ? p : HumanStart.tooClose(tx, ty, otherTx, otherTy);
    }

    /**
     * On the PC that saves the world, between steps (setup by carving, a hot-join): carves a city-state named
     * {@code name} with its centre at {@code tx, ty}, linked by road to the town of each region it touches (a human 6 to
     * 15 tiles away is reached by SOS-120's trade route, as at a classic setup). The land it is carved in follows the
     * split rule (hot-join.md decision 3). The region has no owner: the caller gives it one, then every PC loads the
     * world from this PC's save.
     */
    public static Carved carve(int tx, int ty, String name) {
        outsideStep("carve");
        Session s = session;
        if (s != null) {
            s.editingWorld = true; // a new NPC's court and the like call hooked setters: no player's commands
        }
        try {
            GameCarve.Result r = seeded(s, () -> GameCarve.carve(tx, ty, name));
            return new Carved(r.record.region, r.home, r.record.newNpc(), r.noSlot);
        } finally {
            if (s != null) {
                s.editingWorld = false;
            }
        }
    }

    /**
     * On the PC that saves the world, between steps (removal, Eliminate): un-carves the city-state of {@code region}: its
     * square back to the regions it was cut from, and the roads and paths only it added. A human's faction there is the
     * caller's to remove first. Then every PC loads the world from this PC's save.
     */
    public static void uncarve(int region) {
        outsideStep("uncarve");
        Session s = session;
        if (s != null) {
            s.editingWorld = true;
        }
        try {
            seeded(s, () -> {
                GameCarve.uncarve(region);
                return null;
            });
        } finally {
            if (s != null) {
                s.editingWorld = false;
            }
        }
    }

    /**
     * The region of a carved city-state no human holds any more (its human removed, or eliminated and the city given to
     * a neutral NPC), or -1 (SOS-188, hot-join.md decision 6). The host then asks for {@link #worldEditHold}, un-carves it at the
     * hold step ({@link #uncarve}) and sends the world resync. Any PC, between steps.
     */
    public static int uncarveDue() {
        outsideStep("uncarveDue");
        return GameCarve.ownerless();
    }

    /**
     * Host, between steps: every PC holds at a step a little ahead, as for a desync but with no window and no choice
     * ({@link DesyncHold#edit}), so the host can change the world there and send the world resync
     * ({@link #worldResyncSave}; every PC's {@link #worldResyncLoad} ends the hold). False when a hold is already on.
     */
    public static boolean worldEditHold() {
        Session s = required();
        if (s.streams.isSimulationThread()) {
            throw new IllegalStateException("SOSDET: worldEditHold is called between steps");
        }
        if (s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: only the host holds every PC for a world edit");
        }
        return s.worldEditHold();
    }

    private static void outsideStep(String what) {
        Session s = session;
        if (s != null && s.streams.isSimulationThread()) {
            throw new IllegalStateException("SOSDET: " + what + " is called between steps");
        }
    }

    /**
     * The world hash now, as the hash log's world section takes it ({@code GameHash.worldHash}): the world map, every
     * faction's shared state, the raiders and the calendar; in own-city mode the humans' cities are left out. The mod
     * compares it on every PC after the setup's load, at step 0, before any hash is logged (mod SOS-56). Outside the
     * step only; with or without a session.
     */
    /**
     * Setup, on a PC whose human isn't slot 0, after the setup's save loads: makes this PC's city at its human's capital,
     * centre {@code tx, ty} (the location it picked), as vanilla's finish stage makes the player's; the save holds slot
     * 0's city. Own-city mode, at step 0, between steps. The NPCs' production boosts, which the city's generation would
     * re-roll on this PC only, stay as loaded (mod SOS-56).
     */
    public static void ownCityAt(int tx, int ty) {
        Session s = required();
        if (!s.ownCity || s.clock.step() != 0 || s.streams.isSimulationThread()) {
            throw new IllegalStateException("SOSDET: an own city is made in own-city mode, at step 0, between steps (own city "
                    + s.ownCity + ", step " + s.clock.step() + ")");
        }
        GameOwnCity.make(tx, ty);
    }

    public static long worldHash() {
        Session s = session;
        if (s != null && s.streams.isSimulationThread()) {
            throw new IllegalStateException("SOSDET: the world hash is read between steps");
        }
        return GameHash.worldHash();
    }

    /**
     * This PC's human (ADR 0004): the slot of its faction, a human in the loaded game. Outside the world part
     * {@code FACTIONS.player()} is this human, and the city part runs only its city; in the world part it is the human
     * the world is working on. Set it at step 0, on every PC; slot 0 by default.
     */
    /** This PC's human, also while it views another player's city, when the game's player is that city's owner. */
    public static int local() {
        return required().localHuman;
    }

    public static void localHuman(int slot) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: this PC's human is set before the run (step " + s.clock.step() + ")");
        }
        for (int h : GameHumans.get().slots()) {
            if (h == slot) {
                s.localHuman = slot;
                s.pcHumans[s.ai().localPc()] = slot; // this PC's world commands act for it too
                return;
            }
        }
        throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
    }

    /**
     * PC {@code pc}'s human (ADR 0004): its world commands act for that human, and its city reports are that human's.
     * Set it at step 0, for every PC, the same on every PC; for this PC it also sets {@link #localHuman}.
     */
    public static void pcHuman(int pc, int slot) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: a PC's human is set before the run (step " + s.clock.step() + ")");
        }
        if (pc < 0 || pc >= Session.SLOTS) {
            throw new IllegalArgumentException("SOSDET: PC " + pc + " is out of range");
        }
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        s.pcHumans[pc] = slot;
        if (pc == s.ai().localPc()) {
            s.localHuman = slot;
        }
    }

    /**
     * Host, own-city mode, between steps: removes the human in {@code slot}, whose PC is gone (mod spec §11, SOS-66).
     * A removal entry in the log applies at its stamped step on every PC. First a battle that human is in ends with no
     * result; then each of its armies is disbanded and every region it held is freed, as vanilla destroys a faction,
     * and it stays in its slot, retired. Until that step every PC reads the human's last report the host has and waits
     * for no later one, so feed none of that human's reports after the call.
     *
     * <p>Refused for this PC's own human and while a battle waits for that human's PC's battle save, which can't come: the host
     * returns to the last save then. {@link #removeRefusal} says beforehand whether the call would be refused.
     */
    public static void removeHuman(int slot) {
        remove(slot, false);
    }

    /**
     * Host, own-city mode, between steps: freezes the human in {@code slot}, whose player left and may rejoin (SOS-193,
     * mod spec §11 Freezing a player). It goes as a removal does, from the same entry at the same step, and refused in
     * the same cases ({@link #removeRefusal}); but the human keeps its slot and its capital, and every PC reads its city
     * as its last report showed it, with the transactions for it waiting in the world save, until it rejoins.
     */
    public static void freezeHuman(int slot) {
        remove(slot, true);
    }

    /** Why {@link #freezeHuman} would be refused now, as a sentence for the player, or null (SOS-193). */
    public static String freezeRefusal(int slot) {
        String r = removeRefusal(slot, false);
        if (r != null) {
            return r;
        }
        Session s = required();
        if (s.iced(slot)) {
            return "That player is frozen already.";
        }
        return s.reportToFreeze(slot) ? null : "That player's city hasn't reported yet.";
    }

    /**
     * Rejoin, host (SOS-193, mod spec §11 Freezing a player), between steps at the restart's hold, right after the
     * campaign save every PC reloads: saves the world's sections to {@code file} and returns the world's state no save
     * holds, which humans are retired, and each human's city report the host reads now; every PC then calls
     * {@link #rejoinLoad} with both. The mod holds every PC there; this call holds nothing.
     */
    public static byte[] rejoinOut(Path file) {
        Session s = required();
        if (!s.ownCity || s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host saves a rejoin's world, in own-city mode");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a rejoin's world is saved between steps, not inside one");
        }
        double[] unsaved = GameWorldLoad.unsaved();
        GameWorldLoad.save(file);
        int[] slots = s.humans();
        byte[][] ledgers = new byte[slots.length][];
        byte[][] reports = new byte[slots.length][];
        int size = 0;
        for (int i = 0; i < slots.length; i++) {
            ledgers[i] = s.reports(slots[i]).ledgerOut();
            sosdet.report.CityReport r = s.reports(slots[i]).current();
            reports[i] = r == null ? new byte[0] : r.toBytes();
            size += 4 + reports[i].length;
        }
        byte[] world = new WorldResync(s.clock.step(), s.hashes.epoch() + 1, s.streams.worldDraws(), slots, ledgers,
                unsaved).toBytes();
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4 + world.length + 4 + slots.length * 2 + size);
        b.putInt(world.length).put(world).putInt(slots.length);
        for (int slot : slots) {
            b.put((byte) (s.retired(slot) ? 1 : 0)).put((byte) (s.spectators[slot] ? 1 : 0));
        }
        for (byte[] r : reports) {
            b.putInt(r.length).put(r);
        }
        return b.array();
    }

    /**
     * Rejoin, every PC (SOS-193), in the session between steps after the restart's load and before its first step: loads
     * the world's sections of the host's {@code file} into this PC's game, keeping its city, with the host's world state
     * ({@link #rejoinOut}). The returning PC loaded its own game from its freeze, so its world is older; every other PC
     * loaded its own copy of the host's save and loads the world again, so every world comes from the same load, as at
     * a view's thaw. Then {@link #thawHuman} on every PC. Refused when the human slots differ from the save's: a player
     * joined since the city froze.
     */
    public static void rejoinLoad(Path file, byte[] state) {
        Session s = required();
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a rejoin's world is loaded between steps, not inside one");
        }
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(state);
        byte[] world = new byte[b.getInt()];
        b.get(world);
        WorldResync r = WorldResync.fromBytes(world);
        if (b.getInt() != r.slots.length) {
            throw new IllegalArgumentException("SOSDET: a rejoin's state with mismatched human flags");
        }
        if (!java.util.Arrays.equals(r.slots, s.humans())) {
            throw new IllegalStateException("SOSDET: a rejoin's world of human slots " + java.util.Arrays.toString(r.slots)
                    + " loaded in a game of slots " + java.util.Arrays.toString(s.humans())
                    + ": a player joined since this city froze");
        }
        boolean[] retired = new boolean[r.slots.length];
        boolean[] eliminated = new boolean[r.slots.length];
        for (int i = 0; i < r.slots.length; i++) {
            retired[i] = b.get() == 1;
            eliminated[i] = b.get() == 1;
        }
        // the load counts the soldiers away from each city as the world part would, from its report (SOS-32): every PC
        // reads the host's, as no PC has every other's report yet after the restart's load; the reports this PC has
        // (its own load report, another PC's that came in already) are set aside meanwhile
        sosdet.report.Reports[] aside = s.reportsAside();
        for (int i = 0; i < r.slots.length; i++) {
            byte[] report = new byte[b.getInt()];
            b.get(report);
            if (report.length > 0) {
                s.reports(r.slots[i]).restore(sosdet.report.CityReport.fromBytes(report, s.city().layout()),
                        r.ledger(r.slots[i]));
            }
        }
        s.rejoinWorld(file, r.unsaved, r.worldDraws);
        for (int i = 0; i < r.slots.length; i++) {
            if (retired[i] && !s.retired(r.slots[i])) {
                s.city().retiredAgain(r.slots[i], eliminated[i]); // removed since the returning PC's city froze
            }
        }
        s.reportsBack(aside);
        s.humansChanged();
    }

    /**
     * Rejoin, every PC (SOS-193), after {@link #rejoinLoad}: the frozen human in {@code slot} is frozen no more, and its
     * PC runs its city from here. The transactions that waited for it apply on that PC, in the order they came; every
     * other PC drops them, as it drops any other PC's city's.
     */
    public static void thawHuman(int slot) {
        Session s = required();
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a human thaws between steps, not inside one");
        }
        if (!s.iced(slot)) {
            throw new IllegalStateException("SOSDET: the human in slot " + slot + " is not frozen");
        }
        s.thaw(slot);
    }

    /** True for a slot whose human is frozen ({@link #freezeHuman}): no PC runs its city. */
    public static boolean frozen(int slot) {
        return required().iced(slot);
    }

    private static void remove(int slot, boolean freeze) {
        Session s = required();
        if (!s.ownCity || s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host removes a human, in own-city mode (mode " + s.ai().mode() + ")");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a human is removed between steps, not inside one");
        }
        removable(s, slot);
        if (s.iced(slot)) {
            if (freeze) {
                throw new IllegalStateException("SOSDET: the human in slot " + slot + " is frozen already");
            }
            // a frozen human has no PC and sends no report: it retires at the entry's step (SOS-193)
            s.removing[slot] = true;
            s.ai().captureRemove(AiEntry.ints(slot, -1, -1));
            return;
        }
        String battle = battleRefusal(s, slot);
        if (battle != null) {
            throw new IllegalStateException("SOSDET: " + battle);
        }
        if (freeze && !s.reportToFreeze(slot)) {
            throw new IllegalStateException("SOSDET: the human in slot " + slot + " has no report to freeze its city with");
        }
        int pc = s.pcOf(slot);
        long cutoff = s.receivedTakenAt[slot];
        s.removing[slot] = true;
        s.removeCutoff[slot] = cutoff;
        s.freezing[slot] = freeze;
        s.ai().captureRemove(freeze ? AiEntry.ints(slot, (int) (cutoff >>> 32), (int) cutoff, 1)
                : AiEntry.ints(slot, (int) (cutoff >>> 32), (int) cutoff));
        s.pacer.drop(pc); // its PC is gone: the host's pace waits for it no more
        s.ai().pcGone(pc); // and none of its orders still to come goes into the log
    }

    /**
     * Host, between steps: the PC of the spectator in {@code slot} left (mod spec §11). Nobody waited for it; from the
     * logged step no PC opens a view for it.
     */
    public static void spectatorLeft(int slot) {
        Session s = required();
        if (s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host hears a spectator leave (mode " + s.ai().mode() + ")");
        }
        if (!s.spectators[slot]) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " has no spectator");
        }
        s.ai().captureRemove(AiEntry.ints(slot, -1, -1));
        s.ai().pcGone(s.pcOf(slot));
    }

    /** The one human not retired once others are, the last player standing (mod spec §11); -1 when there is none. */
    public static int lastHuman() {
        Session s = required();
        int last = -1;
        int gone = 0;
        for (int h : s.humans()) {
            if (s.retired(h)) {
                gone++;
            } else if (last >= 0) {
                return -1;
            } else {
                last = h;
            }
        }
        return gone > 0 ? last : -1;
    }

    /**
     * Every PC, own-city mode, at step 0 before the run: a resumed campaign starts without the human in {@code slot},
     * whose player is missing (mod spec §11, SOS-66). It is removed as {@link #removeHuman} does, in the first world
     * part, and no PC waits for its load report.
     */
    public static void removeHumanAtStart(int slot) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: removing a human is for own-city mode");
        }
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: a human is removed at the start before the run (step "
                    + s.clock.step() + ")");
        }
        removable(s, slot);
        s.removing[slot] = true;
        s.removeCutoff[slot] = -1;
        s.removeDue[slot] = true;
    }

    /**
     * Every PC, own-city mode, at step 0 before the run: a resumed campaign starts without the human in {@code slot},
     * whose player is missing, and keeps it frozen, so the player can come back later ({@link #rejoinLoad},
     * {@link #thawHuman}). It freezes as {@link #freezeHuman} does, in the first world part, on every PC alike, and every
     * PC reads its city from the last report the save holds. No PC waits for its load report or its PC. Refused as
     * {@link #freezeAtStartRefusal} says.
     */
    public static void freezeHumanAtStart(int slot) {
        Session s = required();
        if (!s.ownCity) {
            throw new IllegalStateException("SOSDET: freezing a human is for own-city mode");
        }
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: a human is frozen at the start before the run (step "
                    + s.clock.step() + ")");
        }
        removable(s, slot);
        String why = freezeAtStartRefusal(slot);
        if (why != null) {
            throw new IllegalStateException("SOSDET: the human in slot " + slot + " can't freeze at the start: " + why);
        }
        s.removing[slot] = true;
        s.removeCutoff[slot] = -1;
        s.removeDue[slot] = true;
        s.freezing[slot] = true;
    }

    /**
     * Every PC, at step 0: why {@link #freezeHumanAtStart} would refuse the human in {@code slot}, as a sentence for the
     * player, or null when it would freeze it. Every PC loaded the same save, so every PC gives the same answer.
     */
    public static String freezeAtStartRefusal(int slot) {
        Session s = required();
        if (!s.ownCity) {
            return "Freezing a player needs own-city mode.";
        }
        if (slot == s.localHuman) {
            return "The player at this PC can't be frozen.";
        }
        if (slot < 0 || slot >= Session.SLOTS || !s.isHuman(slot)) {
            return "Slot " + slot + " is not a player's.";
        }
        if (s.iced(slot) || s.freezing[slot]) {
            return "That player is frozen already.";
        }
        if (s.retired(slot) || s.removing[slot]) {
            return "That player is already removed.";
        }
        if (s.clock.step() != 0) {
            return "The game has already started.";
        }
        if (s.city().lastReport(slot) == null) {
            return "This campaign was saved by an older version, which keeps no report of that player's city to freeze."
                    + " Remove the player or wait for them instead.";
        }
        return null;
    }

    /**
     * Host, between steps: why {@link #removeHuman} would refuse the human in {@code slot} now, as a sentence for the
     * player, or null when it would remove it (SOS-65). With {@code atStart}, why {@link #removeHumanAtStart} would.
     */
    public static String removeRefusal(int slot, boolean atStart) {
        Session s = required();
        if (!s.ownCity) {
            return "Removing a player needs own-city mode.";
        }
        if (slot == s.localHuman) {
            return "The player at this PC can't be removed.";
        }
        if (slot < 0 || slot >= Session.SLOTS || !s.isHuman(slot)) {
            return "Slot " + slot + " is not a player's.";
        }
        if (s.retired(slot) || s.removing[slot]) {
            return "That player is already removed.";
        }
        if (atStart) {
            return s.clock.step() == 0 ? null : "The game has already started.";
        }
        if (s.ai().mode() != AiMode.HOST) {
            return "Only the host removes a player.";
        }
        String battle = battleRefusal(s, slot);
        return battle == null ? null : Character.toUpperCase(battle.charAt(0)) + battle.substring(1) + ".";
    }

    /** Why a battle keeps the human in {@code slot} from being removed now, or null (SOS-66). */
    private static String battleRefusal(Session s, int slot) {
        OwnBattle b = s.battle;
        if (b != null && b.awaiting && b.human == slot) {
            return "the battle of step " + b.step + " waits for the battle save of slot " + slot
                    + "'s PC, which can't come; return to the last save instead";
        }
        if (s.ai().commandPendingFrom(s.pcOf(slot), sosdet.game.cmd.WorldBattles::isEngage)) {
            // that battle would wait for a battle save from the PC that is gone
            return "slot " + slot + "'s PC engaged a battle that is still to begin; return to the last save instead";
        }
        return null;
    }

    private static void removable(Session s, int slot) {
        if (slot == s.localHuman) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is this PC's human, which is never removed");
        }
        if (slot < 0 || slot >= Session.SLOTS || !s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        if (s.retired(slot) || s.removing[slot]) {
            throw new IllegalStateException("SOSDET: the human in slot " + slot + " is already removed");
        }
    }

    /** True for a slot whose human was removed ({@link #removeHuman}): it owns nothing and nothing runs for it. */
    public static boolean retired(int slot) {
        required();
        return Hooks.retired(slot);
    }

    // ------------------------------------------------------------ deals between humans (SOS-72, plan 0009)

    /**
     * Between steps: why this PC's player can't propose {@code terms} to the human in {@code slot} now, as a sentence for
     * the player, or null. Only this PC's own money and goods can be read here; the other side's are checked when the
     * deal applies, and a deal that no longer holds then is refused on every PC.
     */
    public static String dealRefusal(int slot, DealBook.Terms terms) {
        required();
        return HumanDeals.proposeRefusal(slot, terms);
    }

    /**
     * Between steps: what this PC's player can give of the tradable with index {@code tradable} in a deal, as the deal's
     * check reads its own side (SOS-224): its available stock less the goods leaving its city that the stock still counts.
     */
    public static int dealSpare(int tradable) {
        required();
        return HumanDeals.spare(tradable);
    }

    /** Between steps: this PC's player proposes {@code terms} to the human in {@code slot}. Check {@link #dealRefusal} first. */
    public static void dealPropose(int slot, DealBook.Terms terms) {
        required();
        String why = HumanDeals.proposeRefusal(slot, terms);
        if (why != null) {
            throw new IllegalStateException("SOSDET: a deal refused: " + why);
        }
        HumanDeals.propose(slot, terms);
    }

    /** Between steps: why this PC's player can't accept the proposal {@code id} now, or null. Declining always works. */
    public static String dealAcceptRefusal(int id) {
        required();
        return HumanDeals.acceptRefusal(id);
    }

    /** Between steps: this PC's player answers the proposal {@code id} made to them. */
    public static void dealAnswer(int id, boolean accept) {
        required();
        HumanDeals.answer(id, accept);
    }

    /** Between steps: why this PC's player can't cancel every treaty with the human in {@code slot} now, or null. */
    public static String dealCancelRefusal(int slot) {
        required();
        return HumanDeals.cancelRefusal(slot);
    }

    /**
     * Between steps: this PC's player cancels every treaty with the human in {@code slot} at once, with no proposal and
     * no answer (SOS-76). Check {@link #dealCancelRefusal} first.
     */
    public static void dealCancel(int slot) {
        required();
        String why = HumanDeals.cancelRefusal(slot);
        if (why != null) {
            throw new IllegalStateException("SOSDET: a cancel refused: " + why);
        }
        HumanDeals.cancel(slot);
    }

    /**
     * Between steps: the game second the siege of the capital of the human in {@code slot} began, or -1 when it isn't
     * besieged (SOS-92). A new siege has a new start, so the mod tells each one from the last.
     */
    public static int besiegedSince(int slot) {
        required();
        return Sieges.besiegedSince(slot);
    }

    /** Between steps: this PC's player was eliminated and watches (SOS-111): nothing done here reaches the game. */
    public static boolean spectating() {
        return required().spectating();
    }

    /** Between steps: the human in {@code slot} was eliminated and watches from their PC (SOS-111). */
    public static boolean spectator(int slot) {
        return required().spectators[slot];
    }

    /** The assault on a human's capital running or waiting for its views to thaw, or null (SOS-92 step B). */
    public static Assault assault() {
        return required().assault;
    }

    /**
     * Between steps: the next NPC invasion of a human's capital the world started, the same on every PC, as {step,
     * human, invading faction's index, -1 for rebels or {@link #RAIDERS} for a raider}; null when there is none (SOS-92
     * step F, SOS-143). Each is handed out once.
     */
    public static long[] invasionNoticeTake() {
        return required().invasionNotices.poll();
    }

    /** An invasion notice's invader when a raider invades a human's capital (SOS-143); rebels are -1. */
    public static final int RAIDERS = -2;

    /** Between steps: the next event the step told, the same on every PC in the same order; null when there is none. */
    public static Notice noticeTake() {
        return required().notices.poll();
    }

    /** The last assault over, with its outcome, or null before the first (SOS-92 step B). */
    public static Assault lastAssault() {
        return required().lastAssault;
    }

    /**
     * Once, as the world takes an assault's outcome: that assault, for the mod to tell each side and to log; else null
     * (SOS-92 C). The same step on every PC.
     */
    public static Assault assaultOutcomeTake() {
        Session s = required();
        Assault a = s.assaultOutcome;
        s.assaultOutcome = null;
        return a;
    }

    /**
     * A taken throne whose attacker hasn't chosen what to take yet, or null (SOS-92 D): the attacker's PC shows the
     * choice, and no PC saves meanwhile.
     */
    public static Assault assaultTaken() {
        return required().taken;
    }

    /** Once, as the world applies an attacker's terms: that assault, with what was taken; else null (SOS-92 D). */
    public static Assault assaultTermsTake() {
        Session s = required();
        Assault a = s.assaultTermsOutcome;
        s.assaultTermsOutcome = null;
        return a;
    }

    /**
     * Between steps: the game days left before the capital of the human in {@code slot} may be assaulted, 0 once the
     * wait has passed, or -1 when it isn't besieged (mod spec §9, SOS-92).
     */
    public static int assaultInDays(int slot) {
        required();
        return Sieges.assaultInDays(slot);
    }

    /** Between steps: why this PC's player can't take these terms now, or null (SOS-92 D). */
    public static String assaultTermsRefusal(int kind, int percent, int[] people) {
        required();
        return Sieges.termsRefusal(kind, percent, people);
    }

    /** Between steps: the people a sack could remove from the city of the human in {@code slot}, by race (SOS-92). */
    public static int[] assaultPeopleInCity(int slot) {
        required();
        return Sieges.peopleInCity(slot);
    }

    /**
     * Between steps: this PC's player, whose army took another human's throne, takes {@code kind}
     * ({@code AssaultTerms}) at {@code percent} and removes {@code people}, applied at its step on every PC (SOS-92 D).
     * Check {@link #assaultTermsRefusal} first.
     */
    public static void assaultTerms(int kind, int percent, int[] people) {
        required();
        String why = Sieges.termsRefusal(kind, percent, people);
        if (why != null) {
            throw new IllegalStateException("SOSDET: assault terms refused: " + why);
        }
        Sieges.terms(kind, percent, people);
    }

    /** Between steps: why this PC's player can't sally out of their besieged capital now, or null (SOS-92). */
    public static String sallyRefusal() {
        required();
        return Sieges.sallyRefusal();
    }

    /**
     * Between steps: this PC's player sallies out of their besieged capital: at its step the siege asks them, as at the
     * siege's start, to fight the besiegers (mod spec §9: at any time during the siege, SOS-92). Check
     * {@link #sallyRefusal} first.
     */
    public static void sallyOut() {
        required();
        String why = Sieges.sallyRefusal();
        if (why != null) {
            throw new IllegalStateException("SOSDET: a sally refused: " + why);
        }
        Sieges.sally();
    }

    // ---------------------------------------------------------------- armies stationed at a capital (SOS-233)

    /** Between steps: why this PC's player can't station {@code army} at the capital of the human in {@code host}, or null. */
    public static String stationRefusal(world.entity.army.WArmy army, int host) {
        required();
        return sosdet.game.GameStations.get().refusal(army, host);
    }

    /**
     * Between steps: this PC's player stations {@code army} at the capital of the human in {@code host}, at its step on
     * every PC (mod spec §9, ADR 0011). Check {@link #stationRefusal} first.
     */
    public static void station(world.entity.army.WArmy army, int host) {
        String why = stationRefusal(army, host);
        if (why != null) {
            throw new IllegalStateException("SOSDET: stationing refused: " + why);
        }
        sosdet.game.cmd.Stations.station(army, host);
    }

    /** Between steps: why this PC's player can't send {@code army} away (the host) or call it back (its player), or null. */
    public static String stationEndRefusal(world.entity.army.WArmy army) {
        required();
        return sosdet.game.GameStations.get().endRefusal(army);
    }

    /** Between steps: the host sends {@code army} away, or its player calls it back. Check {@link #stationEndRefusal} first. */
    public static void stationEnd(world.entity.army.WArmy army) {
        String why = stationEndRefusal(army);
        if (why != null) {
            throw new IllegalStateException("SOSDET: ending a stationing refused: " + why);
        }
        sosdet.game.cmd.Stations.end(army);
    }

    /** Between steps: why this PC's player can't supply {@code army}, stationed at its capital, or null. */
    public static String stationSupplyRefusal(world.entity.army.WArmy army) {
        required();
        return sosdet.game.GameStations.get().supplyRefusal(army);
    }

    /**
     * Between steps: this PC's player, the host, fills the supplies of {@code army}, stationed at its capital, from its
     * own stockpiles, as much as they have. Check {@link #stationSupplyRefusal} first.
     */
    public static void stationSupply(world.entity.army.WArmy army) {
        String why = stationSupplyRefusal(army);
        if (why != null) {
            throw new IllegalStateException("SOSDET: supplying refused: " + why);
        }
        sosdet.game.cmd.Stations.supply(army);
    }

    /** Between steps: why this PC's player can't give or take back the host's command of {@code army}'s soldiers, or null. */
    public static String stationGrantRefusal(world.entity.army.WArmy army) {
        return sosdet.game.GameStations.get().grantRefusal(army);
    }

    /**
     * Between steps (owner, 2026-11-19): this PC's player gives the host command of {@code army}'s soldiers in the host's
     * city, or takes it back, at its step on every PC. Check {@link #stationGrantRefusal} first.
     */
    public static void stationGrant(world.entity.army.WArmy army, boolean granted) {
        String why = stationGrantRefusal(army);
        if (why != null) {
            throw new IllegalStateException("SOSDET: the host's command refused: " + why);
        }
        sosdet.game.cmd.Stations.grant(army, granted);
    }

    /**
     * Between steps (owner, 2026-11-19): why this PC's player can't move {@code army} now, or null: a stationed army moves
     * once every division is out of the host's city, in the camp.
     */
    public static String stationMoveRefusal(world.entity.army.WArmy army) {
        required();
        return sosdet.game.GameStations.get().moveRefusal(army);
    }

    /** Between steps (owner, 2026-11-19): why {@code army} can't be attacked directly, or null: a stationed army can't. */
    public static String stationAttackRefusal(world.entity.army.WArmy army) {
        required();
        return Hooks.stationedAttackRefusal(army);
    }

    /**
     * Between steps (owner, 2026-11-19): how many divisions with men of {@code army}, stationed, are in the host's city
     * ({@code inCity}) or in the camp beside it; 0 for an army not stationed.
     */
    public static int stationDivisions(world.entity.army.WArmy army, boolean inCity) {
        required();
        if (army == null || !sosdet.game.GameStations.get().stationed(army)) {
            return 0;
        }
        int n = 0;
        for (int di = 0; di < army.divs().size(); di++) {
            world.army.ADDiv d = army.divs().get(di);
            if (d.men() > 0 && sosdet.game.GameStations.get().inCity(d) == inCity) {
                n++;
            }
        }
        return n;
    }

    /**
     * Between steps (owner, 2026-11-19): the division popup's Leave for the camp for the host city's division
     * {@code div} of army 0: null when it isn't a stationed division this PC's player commands, "" when it may leave
     * now, or why not.
     */
    public static String stationCampState(int div) {
        required();
        return Hooks.campState(game.GAME.ARMIES().player().divisions().get(div));
    }

    /** Between steps (owner, 2026-11-19): the host city's division {@code div} leaves for the camp, as its button does. */
    public static void stationCamp(int div) {
        String why = stationCampState(div);
        if (!"".equals(why)) {
            throw new IllegalStateException("SOSDET: Leave for the camp refused for division " + div + ": " + why);
        }
        Hooks.campPressed(game.GAME.ARMIES().player().divisions().get(div));
    }

    /** Between steps: whether the host commands the soldiers of the {@code i}th stationed army. */
    public static boolean stationGranted(int i) {
        return sosdet.game.GameStations.get().book().granted(i);
    }

    /** Between steps: the number of stationed armies; read each with {@link #stationedArmy} and the others. */
    public static int stationedCount() {
        required();
        return sosdet.game.GameStations.get().book().size();
    }

    /** Between steps: the {@code i}th stationed army, or null when it is gone since the world part's last check. */
    public static world.entity.army.WArmy stationedArmy(int i) {
        sosdet.game.station.StationBook b = sosdet.game.GameStations.get().book();
        return sosdet.game.cmd.Args.army(b.army(i), b.iteration(i));
    }

    /** Between steps: the human whose {@code i}th stationed army it is. */
    public static int stationedOwner(int i) {
        return sosdet.game.GameStations.get().book().owner(i);
    }

    /** Between steps: the human at whose capital the {@code i}th stationed army stands. */
    public static int stationedHost(int i) {
        return sosdet.game.GameStations.get().book().host(i);
    }

    /**
     * Between steps (SOS-234): whether an army of the human in {@code owner} stationed at the capital of the human in
     * {@code host} fights an invasion of it by {@code invader}, as an invasion notice names it ({@link #invasionNoticeTake}:
     * a faction's index, {@link #RAIDERS} or -1). Its soldiers then come into the host's city as the invaders deploy, and
     * its player commands them from a view of the city.
     */
    public static boolean stationFights(int owner, int host, int invader) {
        required();
        return sosdet.game.GameStations.get().fights(owner, host, invader);
    }

    /**
     * Between steps (SOS-234): the human whose stationed army's soldiers division {@code div} of army 0 holds in the city
     * this PC runs (its own, or the one it views), or -1 for one of the city's own.
     */
    public static int stationedDivOwner(int div) {
        required();
        return sosdet.game.GameStationedDivs.get().divs().owner(div);
    }

    /** Between steps: why this PC's player can't declare war on the human in {@code slot} now, or null. */
    public static String warRefusal(int slot) {
        required();
        return HumanDeals.warRefusal(slot);
    }

    /**
     * Between steps: this PC's player declares war on the human in {@code slot} at once, with no answer (SOS-74). Check
     * {@link #warRefusal} first.
     */
    public static void declareWar(int slot) {
        required();
        String why = HumanDeals.warRefusal(slot);
        if (why != null) {
            throw new IllegalStateException("SOSDET: a war refused: " + why);
        }
        HumanDeals.war(slot);
    }

    /** Between steps: why this PC's player can't set a tariff of {@code percent} on the human in {@code slot} now, or null. */
    public static String tariffRefusal(int slot, int percent) {
        required();
        return HumanDeals.tariffRefusal(slot, percent);
    }

    /**
     * Between steps: this PC's player sets their tariff on what the human in {@code slot} sells them, at once, with no
     * answer (SOS-77): 0% to 80% in steps of 5%. Check {@link #tariffRefusal} first.
     */
    public static void setTariff(int slot, int percent) {
        required();
        String why = HumanDeals.tariffRefusal(slot, percent);
        if (why != null) {
            throw new IllegalStateException("SOSDET: a tariff refused: " + why);
        }
        HumanDeals.tariff(slot, percent);
    }

    /**
     * Between steps: why the human in {@code giver} can't give {@code region} (a region index) to the human in
     * {@code receiver} in one deal with the regions {@code chosen}, or null (SOS-73, the region picker). Regions are
     * world state, so both sides can be checked on any PC.
     */
    public static String dealRegionRefusal(int giver, int receiver, int region, int[] chosen) {
        required();
        return HumanDeals.regionRefusal(giver, receiver, region, chosen);
    }

    /** The yearly tribute, in percent of its worth, the human in {@code vassal} pays the human in {@code overlord} (SOS-73). */
    public static int tributePercent(int vassal, int overlord) {
        required();
        return HumanDeals.tributePercent(vassal, overlord);
    }

    /** The tariff the human in {@code setter} puts on what the human in {@code other} sells them, in percent. */
    public static int tariff(int setter, int other) {
        required();
        return HumanDeals.tariffs().rate(setter, other);
    }

    /**
     * What the tariff of the human in {@code buyer} on the human in {@code seller} brought in this year, or last year;
     * with {@code seller} -1, all of {@code buyer}'s tariffs this year.
     */
    public static int tariffRevenue(int buyer, int seller, boolean lastYear) {
        required();
        return HumanDeals.tariffRevenue(buyer, seller, lastYear);
    }

    /**
     * What the human in {@code seller} sold the human in {@code buyer} of the tradable with index {@code tradable} on the
     * market (SOS-135): the items ({@code denari} false) or the denari that reached the seller, in {@code period}, one of
     * {@code TradeTally.THIS_YEAR}, {@code LAST_YEAR} and {@code ALL_TIME}. Deals don't count.
     */
    public static long traded(int seller, int buyer, int tradable, int period, boolean denari) {
        required();
        return HumanDeals.traded(seller, buyer, tradable, period, denari);
    }

    /**
     * Outside the step: true when this PC's human's trade reaches the human in {@code slot}, with or without a trade
     * agreement: the walk caravans take, across the land of a human at peace too, or the guaranteed route to a human 6
     * to 15 tiles away (SOS-134). For the UI; the world part refreshes it as the map and the stances change.
     */
    public static boolean tradeReaches(int slot) {
        required();
        return HumanDeals.tradeReaches(slot);
    }

    /**
     * Outside the step: the price per item the human in {@code slot} last reported for the tradable with index
     * {@code tradable}: their lowest export price ({@code sell}), or their highest import price (SOS-77, the Goods tab).
     */
    public static int reportedPrice(int slot, int tradable, boolean sell) {
        Session s = required();
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        CityReport r = s.reports(slot).current();
        return r == null ? 0 : (int) r.get(sell ? Field.SELL_PRICE_CAP : Field.BUY_PRICE_CAP, tradable);
    }

    /**
     * Outside the step: the stock of the tradable with index {@code tradable} that the human in {@code slot} last
     * reported, as the world reads it (another player's Goods tab, SOS-76); 0 before that human's first report.
     */
    public static int reportedStock(int slot, int tradable) {
        Session s = required();
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        CityReport r = s.reports(slot).current();
        return r == null ? 0 : (int) r.get(Field.HELD, tradable);
    }

    /**
     * Outside the step: the depot of the tradable with index {@code tradable} that the human in {@code slot} last
     * reported (SOS-139). Their Export depot ({@code export}): its capacity for it, or ({@code amount}) the goods in it;
     * their Import depot: its capacity, or the room left in it. The market buys for an Import depot only while its
     * capacity is above 0. 0 before that human's first report.
     */
    public static int reportedDepot(int slot, int tradable, boolean export, boolean amount) {
        Session s = required();
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        CityReport r = s.reports(slot).current();
        if (r == null) {
            return 0;
        }
        Field f = export ? (amount ? Field.EXPORT_AMOUNT : Field.EXPORT_CAP) : (amount ? Field.IMPORT_FREE : Field.IMPORT_CAP);
        return (int) r.get(f, tradable);
    }

    /**
     * Outside the step: what the human in {@code slot} last reported for the roads' cut of the toll, the divisor the
     * market's toll uses when that human buys (SOS-138); 1 before their first report.
     */
    public static double reportedTollDivisor(int slot) {
        Session s = required();
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        CityReport r = s.reports(slot).current();
        double d = r == null ? 0 : r.get(Field.PROXIMITY_TOLL, 0);
        return d > 0 ? d : 1;
    }

    /**
     * Outside the step: true while the capital of the human in {@code slot} is invaded, as the world reads it (its last
     * report and the invasions queued since: SOS-143). For the playtest log.
     */
    public static boolean reportedInvading(int slot) {
        Session s = required();
        if (!s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        return s.reports(slot).current() != null && s.reports(slot).value(Field.INVADING, 0) != 0;
    }

    /** Every open proposal between humans, oldest first: a live view, read on the game thread. */
    public static List<DealBook.Proposal> deals() {
        required();
        return HumanDeals.open();
    }

    /** The latest answers to proposals between humans, oldest first: a live view, read on the game thread. */
    public static List<DealBook.Answer> dealAnswers() {
        required();
        return HumanDeals.answers();
    }

    /**
     * Outside the step only (the rig's probes, a save's per-human sections): reads the game as the human in
     * {@code slot}: {@code FACTIONS.player()} and every per-human slice are that human's until the call that gives
     * back the returned slot (-1: this PC's own human). Throws in the step (SOS-46).
     */
    public static int asHuman(int slot) {
        Session s = required();
        if (s.part >= 0 || !Hooks.outsideStep()) {
            throw new IllegalStateException("SOSDET: reading as another human is for between steps (part " + s.part + ")");
        }
        if (slot >= 0 && !s.isHuman(slot)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human in this game");
        }
        int before = s.viewHuman;
        s.viewHuman = slot;
        return before;
    }

    /** The mod's number for this PC, any on the host too, set before the run: this PC's orders carry it, and only their issuer
     * gets some feedback. */
    public static void localPc(int pc) {
        Session s = required();
        s.ai().localPc(pc);
        s.pacer.ownPc(pc);
    }

    /**
     * Runs {@code action} once after this frame's game update, outside the step, where the game's UI acts: a player's
     * action there is captured as an order or command (the rig's scripted player). Call it on the game thread.
     */
    public static void betweenSteps(Runnable action) {
        required().betweenSteps.add(action);
    }

    /** Peer: its player's orders given since the last call, for the mod to send to the host. */
    public static byte[] ordersOut() {
        return required().ai().ordersOut();
    }

    /**
     * Host: more of peer {@code pc}'s orders (the mod's number for it, from 1; the host's own player is 0), in any
     * pieces. They go into the log like the general's changes and apply at the step the host stamps.
     */
    public static void ordersIn(int pc, byte[] bytes) {
        required().ai().ordersIn(pc, bytes);
    }

    /** Peer: more of the host's AI log, in any pieces. The peer runs at most 30 steps past what it confirms. */
    public static void aiLogIn(byte[] bytes) {
        required().ai().logIn(bytes);
    }

    private static void setAi(AiLog log) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: the AI mode is set before the run (step " + s.clock.step()
                    + "); changing host mid-battle comes with resync (SOS-30)");
        }
        s.ai(log);
    }

    // ------------------------------------------------------------ the state hash and desyncs (requirements §3, §4)

    /** Hash the state every this many steps (30 by default: 0.5 s). Every PC must use the same; set it at step 0. */
    public static void hashEvery(int steps) {
        Session s = required();
        if (s.clock.step() != 0) {
            throw new IllegalStateException("SOSDET: the hash interval is set before the run (step " + s.clock.step() + ")");
        }
        s.hashes.every(steps);
    }

    /** The state hash at a step: a multiple of the interval among the last 64 hashed. */
    public static long hash(long step) {
        return required().hashes.total(step);
    }

    /** The hashes taken since the last call, for the mod to send to the other PCs. */
    public static byte[] hashOut() {
        return required().hashes.out();
    }

    /**
     * Another PC's hashes ({@code pc}: the mod's number for it), in any pieces. Each is compared with this PC's at the
     * same step as soon as both exist; the first difference becomes {@link #desync()}.
     */
    public static void hashIn(int pc, byte[] bytes) {
        required().hashes.in(pc, bytes);
    }

    /**
     * How far another PC has got: the last step its hashes ({@link #hashIn}) have reached, or -1 before the first (and
     * before this PC's own first hash, one hash interval in). The host's pacing ({@link #pace}) reads it.
     */
    public static long peerStep(int pc) {
        return required().hashes.reached(pc);
    }

    /**
     * Host: a step for something every PC must do at one step, such as a campaign save: no PC can have passed it when
     * word of it arrives, at any speed (SOS-90: the lockstep window grows with the speed). About a second away.
     */
    public static long stepPastPeers() {
        return required().ai().pastPeers();
    }

    /**
     * Host: run at most {@code lead} steps past the slowest of these PCs, learnt from their hashes, on top of
     * {@link #runUntil} (mod spec §4: the slowest PC caps the speed; SOS-42). The lead is at least one hash interval; 0
     * turns pacing off.
     */
    public static void pace(int[] pcs, long lead) {
        Session s = required();
        s.pacer.peers(pcs, lead);
        s.spectatorsLeavePace();
    }

    /**
     * Every PC: its game speed follows the agreed speed as each change applies, and on a paced host the governor lowers
     * the agreed speed to what the slowest PC holds, and raises it back toward the host player's when it can (SOS-42).
     * Off by default, so test copies can run at speeds of their own.
     */
    public static void followAgreedSpeed() {
        Session s = required();
        s.followSpeed = true;
        s.pacer.govern(true);
    }

    /**
     * This PC's player only watches (spec 0.12, watch-only viewing): a click that would give an order or a command
     * changes nothing and sends nothing. Camera, windows and selection stay this PC's own. {@code false} lets the player
     * act again; either takes effect at once, since a dropped order never reaches any log (SOS-15).
     */
    public static void watchOnly(boolean on) {
        Session s = required();
        s.ai().watchOnly(on || s.spectating());
    }

    /**
     * Developer tools for this session (plan 0024): the mod's test switch, set on every PC at the session's start. With
     * it on, a click on an entry of the game's developer debug panels goes by the entry's class ({@link DevEntry}): a
     * world entry becomes a command applied in the world part on every PC as the human who clicked, a city entry a
     * command applied in that human's city (on its PC and a viewer's), a local entry or a tool's arming runs at once on
     * this PC, and an entry that is off in multiplayer is refused with a notice. With it off (the default), every click
     * in a session is refused with a notice; without a session the panels are vanilla. Any time, between steps.
     */
    public static void devTools(boolean on) {
        required().debugPanels().devTools(on);
    }

    /** Whether this session has developer tools on ({@link #devTools(boolean)}). */
    public static boolean devTools() {
        return required().debugPanels().devTools();
    }

    /**
     * The entries of a developer debug panel ({@link DevEntry#GENERAL}, {@link DevEntry#WORLD_PANEL} or
     * {@link DevEntry#CITY_PANEL}) as this PC's game last built it, in key order, each with its kind and class: what a
     * mod's test tooling presses with {@link #devPress}. Empty before the game built the panel. Between steps.
     */
    public static List<DevEntry> devEntries(int panel) {
        required();
        return sosdet.game.cmd.Debug.entries(checkedPanel(panel));
    }

    /**
     * Presses the entry {@code key} of {@code panel} as a click on its button does, through the same path: sent as a
     * command, run here, or refused with a notice; a checkbox flips from its value. A tool it arms is this PC's to use.
     * Returns {@link DevEntry#SENT}, {@link DevEntry#RAN}, {@link DevEntry#REFUSED} or {@link DevEntry#UNKNOWN}.
     * Between steps.
     */
    public static int devPress(int panel, String key) {
        required();
        return sosdet.game.cmd.Debug.press(checkedPanel(panel), key);
    }

    /**
     * Places with the tool the placer entry {@code key} of the world or city panel arms, over the tiles {@code x1, y1}
     * to {@code x1 + w - 1, y1 + h - 1} of that map, as a drag or click with the tool would, through the same path: an
     * area tool drags over the whole rectangle (the first placer type it takes), a point tool clicks its first tile's
     * centre, a single or fixed tool its first tile (the fixed tool at its rotation and size), a two-click placer its
     * first tile, then its last. The placer's options go as its buttons show them. A world placer's placement is a world
     * command, a city placer's a city command in this PC's own city. Returns {@link DevEntry#SENT},
     * {@link DevEntry#REFUSED} (with a notice) or {@link DevEntry#UNKNOWN} (no such placer). Between steps.
     */
    public static int devPlace(int panel, String key, int x1, int y1, int w, int h) {
        required();
        if (panel != DevEntry.WORLD_PANEL && panel != DevEntry.CITY_PANEL) {
            throw new IllegalArgumentException("SOSDET: placers are on the world and city panels, not panel " + panel);
        }
        return sosdet.game.cmd.Debug.place(panel, key, x1, y1, w, h);
    }

    /**
     * Test tooling, never a player's (plan 0024): the placement tool armed in the active view's tool manager (else the
     * other view's) clicks as if the mouse were on tile {@code tx, ty} of its map, through the tool's own click from the
     * hooks on: a fixed tool (the landing party, a room item), a single tool, a tile tool, or a point tool at the tile's
     * centre. An area tool, which drags, isn't clicked. Returns false when no such tool is armed. Between steps, with or
     * without a session.
     */
    public static boolean toolClickAt(int tx, int ty) {
        return sosdet.game.ToolClicks.clickAt(tx, ty);
    }

    private static int checkedPanel(int panel) {
        if (panel < DevEntry.GENERAL || panel > DevEntry.CITY_PANEL) {
            throw new IllegalArgumentException("SOSDET: no debug panel " + panel);
        }
        return panel;
    }

    /** A battle division or artillery commanded by the host's AI general (SOS-15). */
    public static final int AI = AiEntry.AI;

    /**
     * Host, between steps: who commands each battle division and each army's artillery from now on (SOS-15).
     * {@code byDivision[i]} is the PC (the mod's numbering, the host 0) or {@link #AI} commanding battle division i,
     * every division of both armies in the game's order; {@code artilleryByArmy[a]} commands army a's artillery. An
     * order or a change of the general for a division or artillery its source doesn't command is skipped on every PC,
     * and each PC's player can select only its own. Applied at the step the host stamps, on every PC; kept in the
     * resync state and in the state hash. {@code null, null}: nothing is restricted again, as before the first table.
     */
    public static void commanders(int[] byDivision, int[] artilleryByArmy) {
        Session s = required();
        if (byDivision != null && (byDivision.length != OwnArmy.divisions() || artilleryByArmy == null
                || artilleryByArmy.length != OwnArmy.armies())) {
            throw new IllegalArgumentException("SOSDET: a commanders table for " + byDivision.length + " divisions and "
                    + (artilleryByArmy == null ? "no" : String.valueOf(artilleryByArmy.length)) + " armies; the battle has "
                    + OwnArmy.divisions() + " and " + OwnArmy.armies());
        }
        s.ai().captureCommanders(Commanders.payload(byDivision, artilleryByArmy));
    }

    /** Division {@code div}'s commander now, or {@link Commanders#UNSET} with no table. */
    public static int commanderOf(int div) {
        return required().ai().commanders().of(div);
    }

    /** Orders and changes of the general skipped because their source didn't command their division or artillery. */
    public static long ordersNotCommanded() {
        return required().ai().commanders().skipped();
    }

    /** The orders and commands this PC's player gave while only watching, all dropped. */
    public static long watchedDropped() {
        return required().ai().watchedDropped();
    }

    /** The speed line every PC shows while a slow PC holds the speed down, or null (SOS-42). */
    public static String speedNotice() {
        return required().speedNoticeNow(System.nanoTime());
    }

    /**
     * Outside the step, on a PC that follows the agreed speed ({@link #followAgreedSpeed}) and isn't the host: the world
     * speed its player pressed since the last call, or 0. Only the host sets the world's speed (mod spec §4), so such a
     * press changes nothing: the buttons go back to the agreed speed at the next frame, and the press is a request for
     * the mod to pass on. Pauses and battles' speeds aren't requests. No allocation.
     */
    public static double takeSpeedAsked() {
        return required().takeSpeedAsked();
    }

    // ------------------------------------------------------------ a battle's restart by vote (mod spec §8, SOS-231)

    /**
     * Outside the step: the battle this PC's player sees now, which a vote can restart, as a {@link BattleKey#toLong}:
     * the battle on the battle map every PC runs, this PC's own battle against NPCs or the one it watches, or the assault
     * on the city it runs. {@link BattleKey#NONE} for none. No allocation.
     */
    public static long battleHere() {
        return required().battleHere();
    }

    /**
     * Outside the step: true once after this PC's player pressed the battle's own Restart (its panel's, or its victory or
     * defeat panel's). In a session that press restarts nothing; the mod asks every player ({@link #restartBattle}).
     */
    public static boolean takeRestartAsked() {
        return required().takeRestartAsked();
    }

    /**
     * Why the battle {@code key} ({@link BattleKey#toLong}) can't be restarted now; null when it can. On the host it also
     * says when a restart is in the log already, or the assault's end.
     */
    public static String restartRefusal(long key) {
        Session s = required();
        BattleKey k = BattleKey.of(key);
        return s.ai().mode() == AiMode.HOST ? s.restartRefusalHost(k) : s.restartRefusal(k);
    }

    /**
     * Host, own-city mode, between steps: the players voted to restart the battle {@code key} (mod spec §8). A restart
     * entry in the log applies at its stamped step on every PC; there every PC skips it alike when the battle can't
     * restart then ({@link Notice#RESTART} says which). A battle every PC runs loads its start at that step on every PC.
     * A local battle's PC loads its battle as generated with the world it ran, and the assault's defender its city as
     * the invasion started; their watchers and viewers load the owner's save from there ({@link View#rejoinAt},
     * {@link #viewOut}, {@link #viewRejoin}), and every other PC reloads its own world. Throws when
     * {@link #restartRefusal} has a reason.
     */
    public static void restartBattle(long key) {
        Session s = required();
        if (!s.ownCity || s.ai().mode() != AiMode.HOST) {
            throw new IllegalStateException("SOSDET: the host restarts a battle, in own-city mode (mode " + s.ai().mode() + ")");
        }
        if (s.streams.inStep()) {
            throw new IllegalStateException("SOSDET: a battle is restarted between steps, not inside one");
        }
        BattleKey k = BattleKey.of(key);
        String why = s.restartRefusalHost(k);
        if (why != null) {
            throw new IllegalStateException("SOSDET: the " + k + " can't restart now: " + why);
        }
        s.restartLogged = k;
        s.ai().captureRestart(AiEntry.ints(k.ints()));
    }

    /** Host: frames the slowest PC held it in, their seconds, and the longest hold in seconds (SOS-42). */
    public static long heldFrames() {
        return required().pacer.heldFrames();
    }

    public static double heldSeconds() {
        return required().pacer.heldSeconds();
    }

    public static double longestHoldSeconds() {
        return required().pacer.longestHoldSeconds();
    }

    /**
     * The steps a second this PC could run, from its frames that didn't wait for another PC, or -1 before the first
     * measure (SOS-94). Each PC sends it with its hashes; the host's governor lowers the speed only for a PC under it.
     */
    public static int capacity() {
        return required().pacer.capacity();
    }

    /** Another PC's capacity, from its last hash, or -1 before the first (SOS-94). */
    public static int capacity(int pc) {
        return (int) required().hashes.capacityOf(pc);
    }

    /**
     * The desync every PC holds for (SOS-53), or null. The host logs the hold when its hashes first differ; every PC
     * applies it at the same step and stops there, while the mod's window names the PC and the host chooses: a world
     * resync at {@link DesyncHold#holdStep} ({@link #worldResyncSave}, then {@link #worldResyncLoad} on every PC, which
     * ends the hold), or saving and leaving ({@link #end}).
     */
    public static DesyncHold desyncHold() {
        return required().desyncHold;
    }

    /**
     * The first report from a PC whose game data isn't this one's (other mods or game files), or null (SOS-159): its
     * {@code what}, {@code theirs}, {@code ours} and {@code pc}. The world waits for that PC's reports from then on, so the
     * mod ends the session.
     */
    public static ReportMismatch reportMismatch() {
        return required().reportMismatch;
    }

    /** The first desync found, or null. */
    public static Desync desync() {
        return required().hashes.desync();
    }

    /** The desync report: the step, the parts of the state that differ, the AI log entries applied last. */
    public static String desyncReport() {
        Session s = required();
        Desync d = s.hashes.desync();
        if (d == null) {
            throw new IllegalStateException("SOSDET: no desync to report");
        }
        // player orders come with SOS-33
        return d.report(s.source(), s.ai().recent(), s.ai().recentOrders());
    }

    /** Debugging: every report in force, value by value, to compare two PCs after a desync in the report section. */
    public static String reportsDump() {
        return required().reportsDump();
    }

    /**
     * Debugging: record where in the game's code every simulation draw comes from, for the last {@code keepSteps}
     * steps (0: off). Slow; for hunting a desync, not for play.
     */
    public static void traceDraws(int keepSteps) {
        Session s = required();
        s.streams.trace = keepSteps == 0 ? null : new DrawTrace(keepSteps);
    }

    /**
     * Test tooling, own-city mode: as {@link #traceDraws}, with the city's draws too, to compare a viewed city with its
     * viewer's copy in the rig (SOS-82).
     */
    public static void traceAllDraws(int keepSteps) {
        traceDraws(keepSteps);
        required().streams.traceWorldOnly = false;
    }

    /**
     * Debugging: the draws of steps {@code from} to {@code to} still kept, one call site per line. The same dump from
     * two PCs differs first at the draw that went differently.
     */
    public static String drawTrace(long from, long to) {
        DrawTrace t = required().streams.trace;
        return t == null ? "" : t.dump(from, to);
    }

    /**
     * How long the last frame's game update took, in nanoseconds (-1 before the first frame of the session; without a
     * session, vanilla's last frame). The current frame's update is still running when the caller asks.
     */
    /** Turns the step profile on or off (SOS-106): the time each game part takes in the step. Timing only. */
    public static void profileSteps(boolean on) {
        Session s = required();
        s.profiler = on ? (s.profiler != null ? s.profiler : new sosdet.game.StepProfiler()) : null;
    }

    /**
     * Turns the component search check on (SyxSpeed plan, stage 1; rig only): every 8th component search runs both
     * the dense way and the vanilla way, and takes the vanilla result. Returns the counts so far as one line.
     */
    public static String compVerify(boolean on) {
        Session s = required();
        java.util.concurrent.atomic.AtomicLongArray c = s.compChecks;
        String line = c == null ? "comp verify off" : String.format(java.util.Locale.ROOT,
                "comp verify: find %d/%d bad, room %d/%d bad, dest %d/%d bad, exists %d/%d bad, nearest cache %d/%d bad,"
                        + " fill cache %d/%d bad, first leg %d/%d bad",
                c.get(0), c.get(1), c.get(2), c.get(3), c.get(4), c.get(5), c.get(6), c.get(7), c.get(8), c.get(9),
                c.get(10), c.get(11), c.get(12), c.get(13));
        s.compChecks = on ? (c != null ? c : new java.util.concurrent.atomic.AtomicLongArray(14)) : null;
        return line;
    }

    /** The step profile since the last call, as one line; "off" when no profile is on. */
    public static String stepProfile() {
        Session s = required();
        return s.profiler == null ? "step profile off" : s.profiler.report();
    }

    public static long lastFrameUpdateNanos() {
        Session s = session;
        return s == null ? vanillaFrameUpdateNanos : s.lastFrameUpdateNanos;
    }

    static void vanillaFrameUpdated(long nanos) {
        vanillaFrameUpdateNanos = nanos;
    }

    /** When the running step started (System.nanoTime), or 0 between steps: for a stall sampler on another thread. */
    public static long stepStartNanos() {
        Session s = session;
        return s == null ? 0 : s.stepStartNanos;
    }

    /**
     * Between steps: adds to {@code out} the money and goods transfers of every human made after the one numbered
     * {@code afterSeq}, oldest first (SOS-81, the playtest log), and returns how many of those were already overwritten.
     * Every PC records the same. {@link #lastTransfer()} gives the number to read after next time.
     */
    public static long transfers(long afterSeq, java.util.List<sosdet.txn.TransferLog.Transfer> out) {
        return required().transfers.read(afterSeq, out);
    }

    /** The number of the latest transfer recorded; 0 before the first. */
    public static long lastTransfer() {
        return required().transfers.last();
    }

    /**
     * Between steps: adds to {@code out} the AI log entries applied or skipped after the one numbered {@code afterSeq},
     * every kind, the general's and the players', oldest first (SOS-249, the playtest log), and returns how many of
     * those were already overwritten (the ring keeps {@link sosdet.ai.AppliedLog#CAPACITY}). Every PC records the same
     * entries, but whether one was skipped may differ ({@link Applied#skipped}). A resync drops the entries past its
     * step, which apply again under new numbers. {@link #lastApplied()} gives the number to read after next time.
     */
    public static long applied(long afterSeq, java.util.List<Applied> out) {
        return required().ai().appliedLog().read(afterSeq, out);
    }

    /** The number of the latest AI log entry applied or skipped; 0 before the first. */
    public static long lastApplied() {
        return required().ai().appliedLog().last();
    }

    /** A command's name for a log, from its id ({@link Applied#command}); "command N" for an id this engine lacks. */
    public static String commandName(int id) {
        return sosdet.game.cmd.Commands.name(id);
    }

    /** An AI log entry kind's name for a log ({@link Applied#kind}), such as "command" or "speed"; "kind N" if unknown. */
    public static String aiKindName(int kind) {
        return AiEntry.kindName(kind);
    }

    /**
     * Between steps: adds to {@code out} the world armies' orders and creations given after the one numbered
     * {@code afterSeq}, every faction's, oldest first (SOS-249, the playtest log), and returns how many of those were
     * already overwritten (the ring keeps {@link sosdet.game.ArmyOrders#CAPACITY}). Every PC records the same. A resync
     * drops the orders past its step, which come again under new numbers. {@link #lastArmyOrder()} gives the number to
     * read after next time.
     */
    public static long armyOrders(long afterSeq, java.util.List<ArmyOrder> out) {
        return required().armyOrders.read(afterSeq, out);
    }

    /** The number of the latest world army order recorded; 0 before the first. */
    public static long lastArmyOrder() {
        return required().armyOrders.last();
    }

    /** Counters and step times since the session began or {@link #resetStats()}. */
    public static Stats stats() {
        Session s = required();
        StepTimes t = s.times;
        return new Stats(s.clock.step(), s.streams.simulationDraws(), s.streams.foreignDraws(), s.pathJobs,
                s.pathNanos, s.jobs.nanos.clone(), t.steps(), t.meanMs(), t.percentileMs(0.5), t.percentileMs(0.95), t.percentileMs(0.99),
                t.percentileMs(0.999), t.maxMs(), t.over100Ms(), t.over1S(), s.ai().mode(), s.ai().applied(),
                s.ai().applied(AiEntry.ARTILLERY), s.ai().pending(), s.ai().appliedOrders(), s.ai().applied(AiEntry.COMMAND),
                s.ai().commandsSkipped(), s.clock.agreedSpeed(),
                s.hashes.taken(), s.hashes.meanMs(), s.hashes.maxMs(),
                s.hashes.compared(), s.hashes.missed(), s.reportsTaken, s.reportNanos, s.reportBytes, s.reportMaxBytes,
                s.reportMisses, s.city == null ? 0 : s.city.layout().count(Shape.BOOST),
                s.city == null ? 0 : s.city.layout().count(Shape.VALUE), s.txns.applied(), s.txns.skipped(),
                s.txns.maxInStep(), s.inputsSent, s.reportsReceived);
    }

    public static void resetStats() {
        required().resetStats();
    }

    static Session session() {
        return session;
    }

    private static Session required() {
        Session s = session;
        if (s == null) {
            throw new IllegalStateException("SOSDET: no session; call Engine.begin() first");
        }
        return s;
    }
}
