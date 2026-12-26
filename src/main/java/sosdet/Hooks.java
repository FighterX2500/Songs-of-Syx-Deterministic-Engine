package sosdet;

import java.nio.file.Path;
import java.util.Random;

import game.GAME;
import game.GAME.GameResource;
import game.boosting.BValue;
import game.faction.FACTIONS;
import game.faction.FCredits.CTYPE;
import game.faction.Faction;
import game.faction.player.PCredits;
import game.faction.player.PTitles;
import game.faction.player.Player;
import init.paths.PATHS;
import init.type.CAUSE_LEAVE;
import init.type.HCLASS_RACE;
import init.trade.TRADABLE;
import init.trade.TRADE_TYPE;
import init.value.Locker;
import init.value.Value;
import settlement.trade.PBuyer;
import settlement.entity.humanoid.Humanoid;
import settlement.stats.Induvidual;
import settlement.trade.PSeller;
import snake2d.SPRITE_RENDERER;
import snake2d.util.datatypes.COORDINATE;
import snake2d.util.rnd.RND;
import sosdet.ai.AiApplier;
import sosdet.ai.Commanders;
import sosdet.ai.AiMode;
import sosdet.game.GameOwnCity;
import sosdet.game.GameReport;
import sosdet.game.GameTitles;
import sosdet.game.StepParts;
import sosdet.game.WorldStatics;
import sosdet.game.cmd.BannerDraft;
import sosdet.game.cmd.HumanDeals;
import sosdet.game.cmd.PlanStash;
import sosdet.hash.HashLog;
import sosdet.report.CityReport;
import sosdet.report.GlobalEvents;
import sosdet.report.Field;
import sosdet.report.Reports;
import sosdet.txn.TransferLog;
import sosdet.txn.Txn;
import sosdet.txn.TxnKind;
import util.data.DOUBLE_O;
import view.main.VIEW;
import world.entity.army.WArmy;
import world.entity.army.WArmyState;

/**
 * What the engine's patches to the game call (docs/hooks.md). Each hook asks one question or reports one
 * event; the answers come from the session. With no session every answer is the vanilla behaviour.
 *
 * <p>Hot paths ({@link #random}, the step hooks): no allocation, no logging.
 */
public final class Hooks {

    /** Seeds for the game's random tile tables, which every process must fill the same way (SOS-23). */
    private static final long TILE_ORDER_SEED = 0x5050L;
    private static final long RANDOM_TABLE_SEED = 0x52414E30L;
    private static final int LOAD_VIEW_SEED = 0x56494557; // "VIEW"
    private static final int[] FIRST_HUMAN = {0};

    private Hooks() {
    }

    // ------------------------------------------------------------ GAME.update: the fixed step (B7)

    /** True with a session: whole fixed steps instead of frame-length sub-steps. */
    public static boolean fixedSteps() {
        return Engine.session() != null;
    }

    /**
     * With a session, clearing a formation clears its whole direction table. Formations are scratch objects the UI
     * shares with the simulation (the move preview and the invasion's deployment use one deployer); a table copied
     * whole, saved whole and grown without being recomputed would carry this PC's preview into the step (SOS-32).
     */
    public static boolean clearWholeFormations() {
        return Engine.session() != null;
    }

    /** A paused frame updates nothing, so paused frames can't change the outcome. */
    public static boolean skipPausedFrame() {
        return Engine.session() != null;
    }

    /**
     * Whether an open window stops game time, as in vanilla: its own pause, and VIEW giving the game no time while the
     * window holds the frame. Not in a session (mod spec section 4): a click there, or a prompt's answer, is a command
     * for a later step, which a stopped PC would hold until the window closed, and every other PC would wait for it
     * (SOS-32, SOS-36). Input still stops at the window.
     */
    public static boolean menusPause() {
        return Engine.session() == null;
    }

    /** No autosave during a session; saves at a step come through the API (SOS-30). */
    public static boolean autoSaveAllowed() {
        return Engine.session() == null;
    }

    /**
     * No quick load during a session: it would load a save on this PC alone, in the middle of the lockstep. Loads in a
     * session come through the API (SOS-79).
     */
    public static boolean quickLoadAllowed() {
        return Engine.session() == null;
    }

    /** Whether order writes should be traced: the draw trace is on and this is the simulation thread in the step. */
    public static boolean tracingOrders() {
        Session s = Engine.session();
        return s != null && s.streams.trace != null && s.streams.inStep() && s.streams.isSimulationThread();
    }

    /** Debugging: a division's order slot was written in the step, with this content hash (see {@link DrawTrace}). */
    public static void traceOrder(int kind, int div, int contentHash) {
        Engine.session().streams.trace.orderSet(String.format(java.util.Locale.ROOT, "SET %s division %d = %08x",
                sosdet.ai.AiEntry.kindName(kind), div, contentHash));
    }

    /** The session's current step (the one running, or the last one run). */
    public static long step() {
        return Engine.session().clock.step();
    }

    /** The length of the step about to run, in game seconds: it follows the agreed speed, so read it every step. */
    public static double stepSeconds() {
        return Engine.session().clock.stepSeconds();
    }

    /**
     * Whole steps this frame completes. {@code setSpeed} is this PC's game speed as the player set it (never the
     * throttled one): the host logs a change of it (B16), and paces itself by the slowest PC (SOS-42). The frame's game
     * time is the real time since the last frame at that speed; vanilla's {@code gameSeconds} only after a long frame.
     */
    public static int stepsFor(double gameSeconds, double setSpeed) {
        return stepsFor(gameSeconds, setSpeed, System.nanoTime());
    }

    static int stepsFor(double gameSeconds, double setSpeed, long now) {
        Session s = Engine.session();
        s.speedSeen(setSpeed);
        double shown = s.takeSpeedShown();
        if (shown > 0) {
            GAME.SPEED.speedSet(shown); // a local battle's buttons show its voted speed (SOS-160)
        }
        s.pace(now);
        s.watchLead(now, setSpeed);
        double speed = frameSpeed(setSpeed); // a local battle's PC keeps the world's pace, whatever the battle's own speed
        if ((s.viewing() != null || s.localHere() != null) && s.ai().mode() == sosdet.ai.AiMode.PEER
                && s.ai().confirmed() - s.clock.step() > VIEW_CATCH_UP_LAG) {
            speed *= VIEW_CATCH_UP; // a viewer behind the host runs faster until it has caught up (SOS-82), a battle PC too
        }
        if (s.watchBehind() > VIEW_CATCH_UP_LAG) {
            speed *= VIEW_CATCH_UP; // the host as a watcher, behind the world it leads
        }
        if (s.viewing() != null && s.ai().mode() == sosdet.ai.AiMode.PEER) {
            // the viewer's limits, on this PC's clock: they only decide whether it asks the host to end the view
            s.viewLimit.update(now, Math.max(0, s.ai().confirmed() - s.clock.step()));
        } else if (s.watchingBattle() != null) {
            s.viewLimit.update(now, s.watchBehind());
        }
        return s.clock.stepsForFrame(now, gameSeconds, speed);
    }

    /** A viewer more than this many steps behind the host's confirmed step catches up (plan 0013). */
    static final int VIEW_CATCH_UP_LAG = 60;
    /** How much faster a viewer runs while it catches up: a 5-second gap closes in about 2 seconds (mod spec §10). */
    static final double VIEW_CATCH_UP = 3.5;

    /**
     * A speed change from the log, at its step: the step length from the next step on, the speed line (with the host
     * player's speed and the PC that held it down, or -1), and, when every PC follows it, this PC's game speed.
     */
    /** The host's desync hold applies at {@code step} on this PC (SOS-53). */
    public static void desyncHold(long step, int pc, long desyncStep) {
        Engine.session().desyncHold(step, pc, desyncStep);
    }

    public static void agreedSpeed(double speed, double wanted, int slowPc) {
        Session s = Engine.session();
        s.clock.agreedSpeed(speed);
        s.speedNotice(speed, wanted, slowPc, System.nanoTime());
        if (s.followSpeed) {
            GAME.SPEED.speedSet(speed);
            s.speedFollowed(speed); // not the host player's own change
        }
    }

    /** The top bar, every frame: the engine's speed line under it, while there is one (SOS-42). */
    public static void renderSpeedLine(SPRITE_RENDERER r, int cx, int y) {
        Session s = Engine.session();
        if (s == null) {
            return;
        }
        String line = s.speedNoticeNow(System.nanoTime());
        if (line != null) {
            s.speedLine().render(r, line, cx, y);
        }
    }

    /** Whole steps this frame's game time completes. */
    public static int stepsFor(double gameSeconds) {
        return Engine.session().clock.stepsFor(gameSeconds);
    }

    /**
     * Starts a step; false when the session may not run further (the frame's other steps are dropped): at its last
     * step, while a map battle's end loads the game saved before it, as a peer already at the host's horizon, or as a follower whose source's
     * report for the step has not come in (ADR 0005 §4). This PC's room plan is lifted out
     * of the simulation before the frame's first step (ADR 0003). The AI log entries due at this step are applied
     * first, before anything else runs.
     */
    public static boolean stepBegin() {
        Session s = Engine.session();
        if (s.viewHuman >= 0) {
            throw new IllegalStateException("SOSDET: Engine.asHuman(" + s.viewHuman + ") still set at a step (SOS-46)");
        }
        if (s.ownCity && s.clock.step() == 0) {
            s.checkPcHumans();
        }
        if (s.ownCity) {
            s.takeRemovals(); // before this PC may run a step: no later report of a removed human is read (SOS-66)
        }
        if (s.ownCity && s.battle == null && s.reportsFrom < 0 && !s.spectating()
                && s.reports(s.localHuman).current() == null && !s.reports(s.localHuman).pending()) {
            // the load report goes out before this PC waits for the others' (SOS-46): with several humans every PC waits
            // for every other's first report, which none would send from a world part it may not run
            // taken at the last step run, so a regular report the next step takes is never a repeat of it
            s.inFlightBack();
            s.takeReport(s.clock.step(), s.clock.step() + 1);
        }
        if (s.debugAt != null && s.clock.step() == s.debugAtStep) {
            Runnable r = s.debugAt;
            s.debugAt = null;
            r.run(); // debugging: the rig's state dump at an exact step (SOS-82)
        }
        s.viewBackStart(); // a viewer before its thaw step loads its own city back (SOS-82)
        s.viewsLost(); // a viewer whose view's owner has gone waits for its city no longer
        s.viewWorldReloads(); // every other PC reloads its world where the owner and the viewer load
        s.localBacks(); // after a local battle's result: its PC loads its city back, every other PC its world (SOS-93)
        s.restarts(); // after a restart's step: the battle's PC loads its start, every PC outside it its world (SOS-231)
        boolean battleAwaited = s.battle != null && s.battle.awaiting; // the battle PC's battle isn't loaded yet
        boolean waits = !s.ai().mayRun(s.clock.step() + 1) || !s.worldMayRun(s.clock.step() + 1)
                || !s.watchMayRun(s.clock.step() + 1);
        if (waits) {
            s.waited = true; // waiting for another PC: counted as held (SOS-90)
        }
        if (s.battleLeaving || battleAwaited || waits || battleAhead(s, s.clock.step() + 1)
                || s.viewHolds(s.clock.step() + 1)) {
            s.clock.hold();
            return false;
        }
        if (!s.clock.begin()) {
            return false;
        }
        s.viewsAt(s.clock.step()); // before anything of the step: a view freezes its viewer from here (SOS-82)
        s.localsAt(s.clock.step()); // and a local battle its human (SOS-93)
        s.plans().lift();
        s.streams.enter();
        // Reseeded every step: the stream depends only on the seed and the step, so a resync needs no random state
        s.streams.reseed(s.citySeed(s.clock.step()));
        if (s.streams.trace != null) {
            s.streams.trace.step(s.clock.step());
        }
        s.stepStartNanos = System.nanoTime(); // timing only, never fed to the simulation
        s.ai().stepBegin(s.clock.step());
        s.localOrders(s.clock.step()); // a local battle's: the fighter's own, or a watcher's from the tape (SOS-109)
        s.battleEndAhead = battleEndAhead(s); // its load ends the battle (SOS-169)
        if (s.moraleArmy >= 0 && !sosdet.game.cmd.MapBattles.holdMorale(s.moraleArmy)) {
            s.moraleArmy = -1; // test tooling: the battle ended here (SOS-162)
        }
        if (s.battle != null && !s.battle.awaiting && s.deployTimer.step(s.clock.stepSeconds(), s.clock.agreedSpeed())) {
            sosdet.game.cmd.MapBattles.deployForAll(); // a human between two didn't press Start in time (SOS-83)
        }
        if (s.battle != null && !s.battle.awaiting && s.removeDue[s.battle.human]) {
            // the battle's human is removed: the battle ends with no result, a step at a time, as its commands would (SOS-66)
            sosdet.game.cmd.MapBattles.endForRemoval();
        }
        return true;
    }

    /**
     * The step the first Close of the running battle's panel applies at, once it is in the log; -1 before, and after it:
     * another player's Close, still in the log once the first ended the battle, ends nothing (SOS-169).
     */
    private static long battleEndAhead(Session s) {
        OwnBattle b = s.battle;
        if (b == null || b.awaiting || b.closeAt >= 0 && b.closeAt < s.clock.step()) {
            return -1;
        }
        if (b.closeAt < 0) {
            b.closeAt = s.ai().commandStep(sosdet.game.cmd.MapBattles::isConclude);
        }
        return b.closeAt;
    }

    /**
     * With the mod's hold before battles on: true while {@code step}'s commands engage a battle on the battle map and the
     * mod hasn't let the step through ({@link Engine#battleGo}), so every PC holds before it alike (SOS-70).
     */
    private static boolean battleAhead(Session s, long step) {
        if (!s.battleHold || s.battle != null || s.battleGo == step) {
            return false;
        }
        if (s.battleAhead == step) {
            return true;
        }
        if (s.pvpEngageAt == step && (s.worldPromptOther >= 0 || s.worldPromptSally >= 0)) { // a battle between two humans engages at a step set the step before (SOS-83)
            s.battleAhead = step;
            return true;
        }
        if (s.ai().commandDue(step, sosdet.game.cmd.WorldBattles::isStorm)) {
            s.battleAhead = step; // every PC saves before an assault too (spec §11, SOS-92)
            return true;
        }
        if (s.worldPromptOther >= 0) { // between two humans one Fight doesn't engage: only pvpEngageAt does
            return false;
        }
        if (s.localBattles && s.worldPromptSally < 0) {
            return false; // a battle against NPCs saves nothing first: the world runs on (spec §11)
        }
        if (!s.ai().commandDue(step, sosdet.game.cmd.WorldBattles::isEngage)) {
            return false;
        }
        s.battleAhead = step;
        return true;
    }

    /** Ends a step; every 30th step (by default) the state hash is taken first, still inside the step (B13). */
    public static void stepEnd() {
        Session s = Engine.session();
        long step = s.clock.step();
        if (s.pathQueue != null) {
            long start = System.nanoTime();
            // the city's paths, queued in the city part: run as the city part, so the report hooks read the live city
            // and FACTIONS.player() is this PC's human, not the world part's current one (SOS-46)
            s.part = StepParts.CITY;
            s.pathJobs += s.paths.run(s.pathQueue);
            s.pathNanos += System.nanoTime() - start;
            s.pathQueue = null;
        }
        s.streams.worldPart(false);
        if (!s.txns.isEmpty()) {
            s.part = StepParts.CITY; // the city tail: the world part's changes to the city apply (ADR 0005 §3)
            s.txns.apply(s.ownTxns); // this PC's human's only (ADR 0004)
        }
        if ((step & 1) == 0 && (s.battle == null || s.battle.awaiting) && s.plans().inGame()) { // unit tests have no game
            s.part = StepParts.CITY;
            sosdet.game.GameProduction.refresh(); // the goods window's rates: the scan vanilla's UI drove (SOS-102)
        }
        if (s.assault != null) {
            s.part = StepParts.CITY; // the city tail: the assault's invasion starts or ends here (SOS-92 B)
            s.assaultStep(step);
        }
        if ((s.battle == null || s.battle.awaiting) && s.plans().inGame() && !sosdet.game.GameStationedDivs.get().idle()) {
            s.part = StepParts.CITY; // a stationed ally's soldiers come into the fight, stay in it and leave it (SOS-234)
            sosdet.game.GameStationedDivs.get().cityStep(s.cityHuman());
        }
        if (s.hashes.due(step)) {
            // an own city's draws are its own: the world part's alone are counted (ADR 0005 §1); in a battle every PC
            // runs the same game, its draws counted from the battle's load (plan 0006)
            boolean battleRuns = s.battle != null && !s.battle.awaiting;
            long draws = s.ownCity && !battleRuns ? s.streams.worldDraws() : s.streams.drawsSinceLoad();
            long clock = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), step), draws), s.ai().applied());
            s.clockParts[0] = draws;
            s.clockParts[1] = s.ai().applied();
            s.clockParts[2] = 0;
            if (s.ai().commanders().hashed()) {
                s.clockParts[2] = s.ai().commanders().hash();
                clock = HashLog.mix(clock, s.ai().commanders().hash()); // left out until a table is set (SOS-15)
            }
            if (s.ownCity && s.humans().length > 1) {
                // the human slots and each PC's: the same table on every PC, or each acts for other humans (SOS-46)
                for (int h : s.humans()) {
                    clock = HashLog.mix(clock, h);
                    if (s.retired(h)) {
                        clock = HashLog.mix(clock, -1); // and which are removed; a game with none hashes as before (SOS-66)
                    }
                    if (s.iced(h)) {
                        clock = HashLog.mix(clock, -2); // and which are frozen (SOS-193)
                    }
                }
                for (int pc : s.pcHumans) {
                    clock = HashLog.mix(clock, pc);
                }
            }
            s.part = -1; // the same part on every PC, whether or not this one ran city paths or a city tail (SOS-46)
            s.hashes.take(step, clock, s.clockParts, s.reportsHash(), s.source());
            s.viewHashes(step);
        }
        s.viewsEnd(step); // a thaw due next step is put off while a battle runs or a world prompt is open (SOS-82)
        long stepNanos = System.nanoTime() - s.stepStartNanos;
        s.times.record(stepNanos);
        if (s.profiler != null)
            s.profiler.stepDone(stepNanos);
        s.frameStepNanos += stepNanos; // this PC's capacity (SOS-94): timing only, never fed to the simulation
        s.stepStartNanos = 0;
        s.part = -1;
        s.streams.leave();
    }

    /**
     * True when the world map must not update in the city view: a session holding the world still. An open world-battle
     * prompt no longer holds it (spec §4, SOS-45): only the battle's armies wait ({@link #armyHeld}).
     */
    /**
     * Patch 10, in the step: the engine's step profile while one is on (SOS-106), for each game part's update; null
     * otherwise, and the part gets vanilla's own. An Object, so that loading Hooks never needs the game's Profiler type
     * (the unit tests run without the game).
     */
    public static Object stepProfiler() {
        Session s = Engine.session();
        return s == null ? null : s.profiler;
    }

    /** Patch 37: true while a rig run checks the dense component search against vanilla's ({@link Engine#compVerify}). */
    public static boolean compVerify() {
        Session s = Engine.session();
        return s != null && s.compChecks != null;
    }

    /**
     * Patch 37, in a verified search: kind 0 find, 1 room find, 2 find to a destination, 3 exists, 4 the nearest cache, 5 the fill cache (6, a first leg's answer, went with patch 41 and game 71.94); {@code same} when
     * the dense search gave what vanilla's did (component, values, path and components visited).
     */
    public static void compVerified(int kind, boolean same) {
        Session s = Engine.session();
        java.util.concurrent.atomic.AtomicLongArray c = s == null ? null : s.compChecks;
        if (c == null)
            return;
        c.incrementAndGet(kind * 2);
        if (!same)
            c.incrementAndGet(kind * 2 + 1);
    }

    /** Patch 10, in the step: the world part runs on a local battle's PC whatever its battle view (SOS-93). */
    public static boolean localWorldPart(int part) {
        Session s = Engine.session();
        return s != null && part == StepParts.WORLD_PART && s.localRuns();
    }

    /** Patch 10, in the step's city part: on a local battle's PC the world's clock runs every step (SOS-93, O3). */
    public static boolean localClock(GameResource r, int part) {
        Session s = Engine.session();
        return s != null && part == StepParts.CITY && s.localRuns() && StepParts.worldClock(r);
    }

    /** True on a local battle's PC while it runs (SOS-93): the battle's Start keeps the world's tick count. */
    public static boolean localBattleHere() {
        Session s = Engine.session();
        return s != null && s.localRuns();
    }

    /**
     * The freeze step's world part, on a local battle's PC: vanilla's Engage generates the battle, on a stream of its
     * own; the world stream goes on as on every other PC, reseeded, its draw count put back (SOS-93). The world's NPC
     * production boosts, which vanilla's generation re-rolls as it clears the city, stay as every other PC has them.
     */
    private static void localGenerate(Session s, long step) {
        LocalBattle b = s.localHere();
        if (b == null || b.freeze != step || b.generate == null) {
            return;
        }
        Runnable generate = b.generate;
        b.generate = null;
        GAME.SPEED.speedSet(1); // as vanilla's battle opens; the world's speed goes on in the log
        s.ownCityState = ViewCity.cityState(s); // put back with the city at the battle's end, as after a view
        long worldDraws = s.streams.worldDraws();
        double[] boosts = sosdet.game.GameWorldLoad.fboostMuls();
        s.streams.reseed(s.battleSeed(step));
        try {
            generate.run();
        } finally {
            sosdet.game.GameWorldLoad.fboostMuls(boosts);
            s.streams.reseed(s.worldSeed(step));
            s.streams.worldDraws(worldDraws);
        }
        if (VIEW.b().state() != null) {
            b.start = sosdet.game.GameResync.captureLocal(); // what its save leaves out, for a restart (SOS-231)
        }
    }

    /**
     * Patch 15, vanilla's Engage (ResolverPlayer.Manual), in a local battle's Engage on every PC: keeps its after-battle,
     * which takes the result's arrays. True when it is a local battle: vanilla's own generation doesn't run now.
     */
    public static boolean localEngaged(java.util.function.Consumer<Object> after) {
        Session s = Engine.session();
        if (s == null || s.engaging == null) {
            return false;
        }
        s.engaging.after = after;
        return true;
    }

    /** Patch 15, in a local battle's Engage: true on the battle PC, which generates the battle at the freeze step. */
    public static boolean localBattleMine() {
        Session s = Engine.session();
        return s != null && s.engaging != null && s.engaging.human == s.localHuman;
    }

    /** Patch 15, on the battle PC: the generation, run at the freeze step ({@link #localGenerate}). */
    public static void localGenerateLater(Runnable generate) {
        Engine.session().engaging.generate = generate;
    }

    // ------------------------------------------------------------ the sally against an invasion (SOS-145)

    /**
     * Patch 99, the invasion message's Attack, on the defender's PC outside the step: in a session the sally is a world
     * command and runs as a local battle, as a world battle's Engage does (spec §9). True when it was taken over.
     */
    public static boolean invasionSally(int ref) {
        if (Engine.session() == null) {
            return false;
        }
        sosdet.game.cmd.MapBattles.invasionSally(ref);
        return true;
    }

    /**
     * The sally command, in the world part on every PC, as the defender: a local battle whose armies are those vanilla's
     * Attack takes, generated on the defender's PC at the freeze step. Skipped (false) on every PC alike when the
     * defender already fights, views or is viewed in a battle, a battle between humans runs, or the allies of an earlier
     * Attack are being asked. {@code invader} is the invader's faction, -1 for raiders and rebels.
     *
     * <p>Every allied human with an army within 4 tiles of the capital, and every human with an army stationed at it
     * (SOS-233), at war with the invader, is asked Join or Stay out first, as a battle's prompt asks (mod spec §9, SOS-232); the sally engages once each answered or after 30 s.
     * While another world prompt is open, nobody is asked, as before (the prompt is one at a time).
     */
    public static boolean invasionSallyEngage(int ref, int invader) {
        Session s = Engine.session();
        int human = s.currentHuman;
        if (!s.localBattles || s.locals[human] != null || s.battle != null || s.frozen(human)
                || s.worldPrompt instanceof SallyLayout.Ask) {
            return false;
        }
        sosdet.game.GameSally.Near near = s.worldPrompt != null ? null : sosdet.game.GameSally.near(SallyLayout.REACH_TILES);
        int[] asked = near == null ? Session.NO_ARMIES : SallyLayout.asked(human, near.owners, near.distances,
                h -> sosdet.game.GameSally.atWar(h, invader) && !s.localBusy(h) // near holds only allies' and stationed armies
                        && s.locals[h] == null && !s.retired(h) && !s.iced(h));
        s.alliesSeen = "step " + s.clock.step() + ": sally of human " + human + " against " + invader + ", armies near "
                + (near == null ? "not looked for (a prompt is open)" : java.util.Arrays.toString(near.owners) + " at "
                + java.util.Arrays.toString(near.distances)) + ", asked " + java.util.Arrays.toString(asked);
        if (asked.length == 0) {
            sallyEngage(s, human, ref, Session.NO_ARMIES);
            return true;
        }
        int[] own = sosdet.game.GameSally.armies();
        int[] held = java.util.Arrays.copyOf(own, own.length + near.armies.length);
        int n = own.length;
        for (int k = 0; k < near.armies.length; k++) {
            if (contains(asked, near.owners[k])) {
                held[n++] = near.armies[k];
            }
        }
        s.worldPrompt = new SallyLayout.Ask(human, ref, invader);
        s.worldPromptClose = () -> {
        };
        s.worldPromptTimeout = Hooks::worldPromptEngageNext; // allies who didn't answer stay out
        s.worldPromptArmies = java.util.Arrays.copyOf(held, n); // they wait in place while the allies answer
        s.worldPromptHuman = human;
        s.allies = asked;
        s.allyAnswers = new int[asked.length];
        s.worldPromptReady = 3; // the defender has chosen to fight: it engages once the allies answered
        s.pvpEngageAt = -1;
        s.promptTimer.open();
        return true;
    }

    /** True while the open world prompt asks allies to join a sally (SOS-232). */
    public static boolean sallyAsking() {
        Session s = Engine.session();
        return s != null && s.worldPrompt instanceof SallyLayout.Ask;
    }

    /**
     * In the world part, at the step set when every ally answered or the time ran out: the sally engages with the allies
     * who joined, as the defender, unless the defender began another battle since.
     */
    private static void sallyAskEngage(Session s) {
        SallyLayout.Ask a = (SallyLayout.Ask) s.worldPrompt;
        int[] joined = s.alliesJoined(a.human); // the chat hears who joined and who stayed out
        worldPromptClose();
        s.closedPromptArmies = Session.NO_ARMIES;
        if (!s.localBattles || s.locals[a.human] != null || s.battle != null || s.frozen(a.human) || s.retired(a.human)) {
            return;
        }
        int[] free = new int[joined.length];
        int n = 0;
        for (int h : joined) {
            if (!s.localBusy(h) && s.locals[h] == null && !s.retired(h) && !s.iced(h)) {
                free[n++] = h; // one who began another battle meanwhile stays out of this one
            }
        }
        int was = currentHumanSwap(a.human);
        try {
            sallyEngage(s, a.human, a.ref, java.util.Arrays.copyOf(free, n));
        } finally {
            currentHumanSwap(was);
        }
    }

    /** In the world part, as the defender: the sally's local battle, with the {@code allies} who joined it. */
    private static void sallyEngage(Session s, int human, int ref, int[] allies) {
        long step = s.clock.step();
        int[] own = sosdet.game.GameSally.armies();
        SallyLayout layout = allies.length == 0 ? null : sallyLayout(human, own, allies);
        LocalBattle b = s.localSally(step, human, layout == null ? own : layout.allArmies(),
                layout == null ? Session.NO_ARMIES : layout.allyHumans());
        for (int c = 0; c < b.roster.commanders.length; c++) {
            b.roster.reports[c] = s.reports(b.roster.commanders[c]).current();
        }
        if (layout != null) {
            s.sallySeen = "step " + step + ": sally of human " + human + ", commanders "
                    + java.util.Arrays.toString(layout.commanders) + ", divisions " + java.util.Arrays.toString(layout.divisions)
                    + ", power " + java.util.Arrays.toString(layout.power);
            b.sally = layout;
            BattleAllies.owners(b.roster, layout.owners(init.constant.Config.battle().DIVISIONS_PER_ARMY), Session.NO_ARMIES);
            // the battle PC builds the allies' divisions now, where the world reads every human's alike, on a stream
            // of its own; the world stream goes on alike on every PC after it, as after a local battle's Engage
            long worldDraws = s.streams.worldDraws();
            s.streams.reseed(s.battleSeed(step));
            try {
                if (human == s.localHuman) {
                    java.util.List<game.battle.util.DivGeneration> divs = new java.util.ArrayList<>();
                    for (int c = 1; c < layout.commanders.length; c++) {
                        divs.addAll(sosdet.game.GameSally.generate(layout.armies[c], layout.iterations[c], layout.divisions[c]));
                    }
                    b.sallyAllyDivs = divs;
                }
            } finally {
                s.streams.reseed(s.afterEngageSeed(step));
                s.streams.worldDraws(worldDraws);
            }
        }
        if (human == s.localHuman) {
            b.generate = () -> sallyGenerate(b, ref);
        }
        b.after = r -> sallyResult(human, ref, b, (Object[]) r);
    }

    /**
     * In the world part, as the defender, on every PC: who brings what into a sally with {@code allies}: each one's armies
     * near the capital, their divisions within the side's slots, and their strength now. An ally with no army near any
     * more stays out. Null when no ally is left.
     */
    private static SallyLayout sallyLayout(int human, int[] own, int[] allies) {
        sosdet.game.GameSally.Near near = sosdet.game.GameSally.near(SallyLayout.REACH_TILES);
        int[] commanders = new int[allies.length + 1];
        int[][] armies = new int[commanders.length][];
        commanders[0] = human;
        armies[0] = own;
        int n = 1;
        for (int ally : allies) {
            int[] mine = new int[near.armies.length];
            int k = 0;
            for (int i = 0; i < near.armies.length; i++) {
                if (near.owners[i] == ally && near.distances[i] <= SallyLayout.REACH_TILES) {
                    mine[k++] = near.armies[i];
                }
            }
            if (k > 0) {
                commanders[n] = ally;
                armies[n++] = java.util.Arrays.copyOf(mine, k);
            }
        }
        if (n == 1) {
            return null;
        }
        commanders = java.util.Arrays.copyOf(commanders, n);
        armies = java.util.Arrays.copyOf(armies, n);
        int[][] iterations = new int[n][];
        int[] wanted = new int[n];
        int[] power = new int[n];
        int garrison = sosdet.game.GameSally.garrison();
        wanted[0] = garrison;
        power[0] = sosdet.game.GameSally.garrisonPower();
        for (int c = 0; c < n; c++) {
            iterations[c] = new int[armies[c].length];
            for (int k = 0; k < armies[c].length; k++) {
                iterations[c][k] = sosdet.game.GameSally.iteration(armies[c][k]);
                wanted[c] += sosdet.game.GameSally.divisions(armies[c][k]);
                power[c] += sosdet.game.GameSally.power(armies[c][k]);
            }
        }
        int[] divisions = SallyLayout.slots(garrison, wanted, init.constant.Config.battle().DIVISIONS_PER_ARMY);
        return new SallyLayout(commanders, armies, iterations, divisions, power);
    }

    /**
     * The battle PC, at the freeze step ({@link #localGenerate}): vanilla's Attack, as the defender. When the invaders
     * began their assault since the click, there is no battle: the local battle ends with no result on every PC.
     */
    private static void sallyGenerate(LocalBattle b, int ref) {
        Session s = Engine.session();
        int was = currentHumanSwap(b.human);
        boolean made;
        s.sallyGenerating = b;
        try {
            made = sosdet.game.GameSally.generate(ref);
        } finally {
            s.sallyGenerating = null;
            b.sallyAllyDivs = null;
            currentHumanSwap(was);
        }
        if (!made) {
            b.resultSent = true;
            orderCapture(sosdet.ai.AiEntry.COMMAND, -1, sosdet.game.cmd.MapBattles.localCalledOffCommand(b.human));
        }
    }

    /**
     * Patch 99, vanilla's Attack as it builds the sally's battle: how many divisions the defender's side gives the
     * defender, its garrison and then its own armies near (SOS-232). No limit but vanilla's without allies.
     */
    public static int sallyOwnDivisions() {
        Session s = Engine.session();
        LocalBattle b = s == null ? null : s.sallyGenerating;
        return b == null || b.sally == null ? Integer.MAX_VALUE : b.sally.divisions[0];
    }

    /** Patch 99, right after: the allies' divisions, which the world part built at Engage, after the defender's (SOS-232). */
    public static void sallyAllies(snake2d.util.sets.ArrayList<game.battle.util.DivGeneration> divs) {
        Session s = Engine.session();
        LocalBattle b = s == null ? null : s.sallyGenerating;
        if (b == null || b.sallyAllyDivs == null) {
            return;
        }
        for (game.battle.util.DivGeneration d : b.sallyAllyDivs) {
            if (divs.hasRoom()) {
                divs.add(d);
            }
        }
        b.sallyAllyDivs = null;
    }

    /**
     * Every PC, the sally's after-battle in the world part ({@code Session.localAfter}): the result goes to the defender's
     * city, where vanilla's after-battle runs; its world effects come back through that city's report (B4). With allies
     * (SOS-232), each ally's divisions get their survivors here, in the world, and only the defender's go to its city;
     * a victory's spoils and captives are shared there by power.
     */
    private static void sallyResult(int human, int ref, LocalBattle b, Object[] result) {
        if ((Integer) result[0] < 0) {
            return; // called off: no battle was fought
        }
        Txn x = toCity(TxnKind.SALLY_RESULT);
        x.human = human;
        x.i = ref;
        x.b = result;
        SallyLayout l = b.sally;
        if (l == null) {
            return;
        }
        int[] survivors = (int[]) result[4];
        double[] experience = (double[]) result[5];
        for (int c = 1; c < l.commanders.length; c++) {
            int first = l.first(c);
            for (int k = 0; k < l.divisions[c] && first + k < survivors.length; k++) {
                sosdet.game.GameSally.resolve(l.armies[c], l.iterations[c], k, survivors[first + k], experience[first + k]);
            }
        }
        Object[] own = result.clone();
        own[4] = SallyLayout.head(survivors, l.divisions[0]);
        own[5] = SallyLayout.head(experience, l.divisions[0]);
        x.b = own;
        if ((Integer) result[0] == world.battle.spec.BATTLE_RESULT.VICTORY.ordinal()) {
            boolean[] gone = new boolean[l.commanders.length];
            for (int c = 0; c < gone.length; c++) {
                int rc = b.roster.commander(l.commanders[c]);
                gone[c] = rc >= 0 && b.roster.gone[rc];
            }
            x.c = new Object[] {l, gone};
        }
    }

    /**
     * The defender's city tail, a sally's result ({@code TxnKind.SALLY_RESULT}): vanilla's after-battle, with the
     * allies' shares of a victory at hand for {@link #sallySpoils} (SOS-232).
     */
    public static void sallyAfter(int ref, Object[] result, Object shares) {
        Session s = Engine.session();
        Object[] sh = (Object[]) shares;
        s.sallySharing = sh == null ? null : (SallyLayout) sh[0];
        s.sallyGone = sh == null ? null : (boolean[]) sh[1];
        try {
            sosdet.game.GameSally.after(ref, result);
        } finally {
            s.sallySharing = null;
            s.sallyGone = null;
        }
    }

    /**
     * Patch 99, vanilla's after-battle of a won sally, before its spoils window: with allies, {@code spoils} (goods and
     * captives by tradable) keeps the defender's share by power, and each ally's share goes in the city's report, for
     * the world part to ship to that ally's capital (mod spec §9, SOS-232).
     */
    public static void sallySpoils(int[] spoils) {
        Session s = inCityPart();
        if (s == null || s.sallySharing == null) {
            return;
        }
        SallyLayout l = s.sallySharing;
        int[][] parts = l.shares(spoils, s.sallyGone);
        System.arraycopy(parts[0], 0, spoils, 0, spoils.length);
        s.sallySeen += "; the defender keeps " + java.util.Arrays.stream(spoils).sum() + " of "
                + java.util.Arrays.stream(parts).mapToInt(x -> java.util.Arrays.stream(x).sum()).sum(); // its own PC only
        for (int c = 1; c < parts.length; c++) {
            if (java.util.Arrays.stream(parts[c]).anyMatch(v -> v > 0)) {
                s.cityInputs.add(new sosdet.report.Input(sosdet.report.InputKind.SALLY_SPOILS, l.commanders[c],
                        SallyLayout.encode(parts[c])));
            }
        }
    }

    /** The world part, the defender's report applying ({@code GameInputs}): an ally's share of a sally leaves by caravan. */
    public static void sallySpoilsArrive(int ally, byte[] share) {
        Session s = Engine.session();
        int[] parts = SallyLayout.decode(share, init.trade.TR.ALL().size());
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] > 0) {
                t.append(' ').append(init.trade.TR.ALL().get(i).key()).append('=').append(parts[i]);
            }
        }
        s.sallySeen += "; step " + s.clock.step() + ": human " + ally + "'s share from human " + s.currentHuman + ":" + t;
        sosdet.game.GameSally.ship(s.currentHuman, ally, parts);
    }

    /** Test tooling: the last sally with allies, as {@link #sallySpoilsArrive} and the Engage saw it; empty before any. */
    public static String sallySeen() {
        Session s = Engine.session();
        return s == null ? "" : s.sallySeen;
    }

    /**
     * Patch 99, the battle's exit on a local battle's PC (Retreat, or Close on the victory or defeat panel): its result
     * goes to every PC as a command, applied at the step the host stamps; nothing loads now. True when it is a local
     * battle; false for vanilla's exit.
     */
    public static boolean localExit(Object result) {
        Session s = Engine.session();
        if (s == null || !s.localRuns()) {
            return false;
        }
        LocalBattle b = s.localHere(); // null on a watcher: the fighter's result is the one that counts
        if (b != null && !b.resultSent) {
            b.resultSent = true;
            orderCapture(sosdet.ai.AiEntry.COMMAND, -1, sosdet.game.cmd.MapBattles.localResultCommand(b.human, result, b.roster.goneHumans()));
        }
        return true;
    }

    /**
     * Patch 10, as a step starts: the game's update counter for this step (see {@link #updateLoaded}). The session's
     * first step sets it from the world's calendar, which every PC has alike, one per 1x step of game time since the
     * world began: so it only grows from one session to the next, and a PC that loaded an older save of its city counts
     * as the others do (SOS-208).
     */
    public static int updateSeen(int updateI) {
        long ticks = (long) Math.floor(game.time.TIME.currentSecond() / Engine.STEP_SECONDS);
        return Engine.session().updateSeen(updateI, (int) (ticks & 0x3FFF_FFFFL));
    }

    /**
     * Patch 10, a save's load: the game's update counter. It counts one per step on every PC, but a save holds it as it
     * was: a city loaded back after a battle or a view would run behind the other PCs, and the world's caches keyed on it
     * would refresh at other steps there (rig run S9E, a desync on a human's war timer 11,000 steps after the battles).
     */
    public static int updateLoaded(int saved) {
        Session s = Engine.session();
        return s == null ? saved : s.updateLoaded(saved);
    }

    /** Inside the result command: see {@link Session#localGone}. */
    public static void localGone(int human, int[] gone) {
        Session s = Engine.session();
        if (s != null) {
            s.localGone(human, gone);
        }
    }

    /** Inside an ally's order in a local battle (SOS-119). */
    public static boolean localAllyOrder(int kind, int div, byte[] payload) {
        Session s = Engine.session();
        if (s != null) {
            s.localAllyOrder(kind, div, payload);
        }
        return true;
    }

    /** True on the PC of a commander in a local battle with an ally, where a speed button is a vote (SOS-119). */
    public static boolean localCommander() {
        Session s = Engine.session();
        if (s == null) {
            return false;
        }
        LocalBattle b = s.localHere();
        return s.allyHere() != null || b != null && b.roster.allies();
    }

    /** True while this PC's speed press is a commander's vote: a battle on every PC, a sally's too, or a joined local one. */
    public static boolean speedVoteHere() {
        Session s = Engine.session();
        return s != null && (s.battleVoting() || localCommander());
    }

    /** Inside a commander's vote or pause in a local battle (SOS-119). */
    public static boolean localVote(double speed) {
        Session s = Engine.session();
        if (s != null) {
            s.localVote(speed);
        }
        return true;
    }

    /** The result command, inside the step on every PC: the battle's result, applied once (SOS-93). */
    public static boolean localResult(int human, Object result) {
        Session s = Engine.session();
        return s != null && s.localResult(s.clock.step(), human, result);
    }

    /**
     * Patch 10: the frame's speed: the game's, but on a local battle's PC the game's speed is the battle's own, so the
     * frame takes the world's: a paused battle's world runs on, and a fast one's stays at the agreed speed (SOS-93).
     * The host holds that speed too while a peer fights: the peer generating its battle is waited for by no pace.
     */
    public static double frameSpeed(double speed) {
        Session s = Engine.session();
        if (s == null) {
            return speed;
        }
        if (s.battleVoting()) {
            return speed <= 0 ? speed : s.clock.agreedSpeed(); // a press is a vote until the commanders agree (spec §8)
        }
        if (s.localRuns()) {
            return s.clock.agreedSpeed();
        }
        return s.localCapped() ? Math.min(speed, s.clock.agreedSpeed()) : speed;
    }

    /**
     * Patch 15, the world battles' polls: true when a battle between these armies waits for a local battle: a human of
     * theirs is fighting one, or one of them stands in one (spec §8). {@code b} may be null.
     */
    public static boolean localWaits(WArmy a, WArmy b) {
        Session s = Engine.session();
        return s != null && (localWaits(s, a) || b != null && localWaits(s, b));
    }

    private static boolean localWaits(Session s, WArmy a) {
        if (a.faction() != null && s.localBusy(a.faction().index())) {
            return true;
        }
        for (LocalBattle b : s.locals) {
            if (b != null && contains(b.armies, a.armyIndex())) {
                return true;
            }
        }
        return false;
    }

    /** Patch 15, the polls of regions: true while a prompt about this faction's region waits for its local battle. */
    public static boolean localWaits(game.faction.Faction f) {
        Session s = Engine.session();
        return s != null && f != null && s.localBusy(f.index());
    }

    /** Patch 10: the battle's own pause on its PC: its resources stand still, as in deployment; the world runs on. */
    public static boolean localPaused() {
        Session s = Engine.session();
        return s != null && s.localPaused();
    }

    /** Patch 10: true for a resource of the battle itself, which runs again in a local battle's extra rounds. */
    public static boolean localRound(GameResource r) {
        return StepParts.battleRound(r);
    }

    /** Patch 10: how many more times the battle's resources run in this part of this step. */
    public static int localExtraRounds(int part, boolean deploying) {
        Session s = Engine.session();
        return s == null || deploying || part != StepParts.CITY ? 0 : s.localExtraRounds();
    }

    private static boolean contains(int[] values, int value) {
        for (int v : values) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }

    public static boolean worldHeld() {
        Session s = Engine.session();
        return s != null && (s.worldHeld || s.assaultHolds(s.clock.step())); // an assault holds it too (SOS-92 B)
    }

    // ------------------------------------------------------------ the assault on a human's capital (SOS-92 step B)

    /** {@code Invasion}'s ends ({@link #assaultOutcome}): the defender held, the invaders took the throne, they withdrew. */
    public static final int ASSAULT_HELD = Assault.HELD;
    public static final int ASSAULT_TAKEN = Assault.TAKEN;
    public static final int ASSAULT_RETREAT = Assault.RETREAT;

    /** True while the assault's invasion is being built: {@code Invasion} starts at the bombardment, with no warning. */
    public static boolean assaultStarting() {
        Session s = Engine.session();
        return s != null && s.assaultStarting;
    }

    /** True while an assault's invasion runs in the defender's city, on every PC that runs it. */
    public static boolean assaultRuns() {
        Session s = Engine.session();
        return s != null && s.assault != null && s.assault.started && s.assault.endStep < 0;
    }

    /** Why no assault can start now (a battle, an open view, another assault); null when one can. */
    public static String assaultRefusal() {
        Session s = Engine.session();
        return s == null ? "No session." : s.assaultRefusal();
    }

    /** True while an assault on the capital of the human in {@code slot} runs or waits for its views. */
    public static boolean assaultOf(int slot) {
        Session s = Engine.session();
        return s != null && s.assault != null && s.assault.defender == slot;
    }

    /** In the world part at Storm's step: the assault begins on every PC ({@link Session#assaultBegin}). */
    public static void assaultBegin(int attacker, int defender, Object spec, int[] armies, int men, int[] divOwners,
            int[] attackers, int[] attackerMen) {
        Session s = Engine.session();
        s.assaultBegin(s.clock.step(), attacker, defender, spec, armies, men, divOwners, attackers, attackerMen);
    }

    /** In the step, every PC: tells the mod of an event ({@link Notice}). */
    public static void notice(int kind, int first, int second, int value) {
        Engine.session().notice(kind, first, second, value);
    }

    /** {@code ASSAULT_TERMS} in the world part: the attacker's choice after a taken throne (SOS-92 D). */
    public static boolean assaultTerms(int attacker, int kind, int percent, int[] people) {
        Session s = Engine.session();
        return s != null && s.assaultTerms(attacker, kind, percent, people);
    }

    /** In the world part: {@code people} ({@code AssaultTerms}'s flat counts) leave the city of the human in {@code human}. */
    public static void removePeople(int human, int[] people) {
        Txn x = toCity(TxnKind.REMOVE_PEOPLE);
        if (x == null) {
            throw new IllegalStateException("SOSDET: people removed from the city of human " + human + " outside the world part");
        }
        x.human = human;
        x.a = people;
    }

    /** The rig's {@code ASSAULT_END} in the world part: the running assault's invasion ends with {@code outcome}. */
    public static boolean assaultForce(int outcome) {
        Session s = Engine.session();
        if (s == null || s.assault == null || !s.assault.started || s.assault.endStep >= 0 || outcome < Assault.HELD
                || outcome > Assault.RETREAT) {
            return false;
        }
        s.assault.forced = outcome;
        return true;
    }

    /** {@code Invasion.update}, as the assault's invasion ends in the step: the same on every PC that runs the city. */
    public static void assaultOutcome(int outcome) {
        Session s = Engine.session();
        if (s != null && s.assault != null && s.assault.started && s.assault.detected < 0) {
            assaultSurvivors();
            s.assault.detected = outcome;
        }
    }

    /** {@code Invasion}, before the invaders leave the city at the assault's end: those alive stay in their armies. */
    public static void assaultSurvivors() {
        Session s = Engine.session();
        if (s != null && s.assault != null && s.assault.survivors < 0) {
            s.assault.survivors = sosdet.game.GameAssault.invaders(s.assault.invasionRef);
        }
    }

    /** The host's {@link sosdet.ai.AiEntry#ASSAULT_END} at its step, every PC. */
    public static void assaultEnded(long step, int outcome, int survivors) {
        Engine.session().assaultEnded(step, outcome, survivors);
    }

    // ------------------------------------------------------------ a battle's restart by vote (mod spec §8, SOS-231)

    /** The host's {@link sosdet.ai.AiEntry#RESTART} at its step, every PC: the battle's kind, human and start step. */
    public static void battleRestart(long step, int kind, int human, int stepHigh, int stepLow) {
        Engine.session().battleRestart(step, BattleKey.ofInts(kind, human, stepHigh, stepLow));
    }

    /** This PC's player pressed the battle's own Restart, outside the step: the mod asks every player (SOS-231). */
    public static void restartAsked() {
        Session s = Engine.session();
        if (s != null) {
            s.restartAsked = true;
        }
    }

    /**
     * True for an army in the open world-battle prompt, either side: it waits in place until the prompt is answered or
     * its time runs out (spec §16, owner 2026-10-25, SOS-45). The prompt opens and closes inside the step on every PC
     * alike, so every PC holds the same armies at the same steps. Per army and world update: no allocation.
     */
    public static boolean armyHeld(WArmy a) {
        Session s = Engine.session();
        if (s == null) {
            return false;
        }
        if (frozenFaction(a.faction())) {
            return true; // a frozen human's army stands still until its human rejoins (SOS-193)
        }
        int index = a.armyIndex();
        for (LocalBattle b : s.locals) {
            if (b != null && contains(b.armies, index)) {
                return true; // a local battle's armies wait until its result applies (SOS-93)
            }
        }
        int[] held = s.worldPromptArmies;
        if (held.length == 0) {
            return false;
        }
        for (int h : held) {
            if (h == index) {
                return true;
            }
        }
        return false;
    }

    /** True with a session: the battle state updates inside the step, not from the battle view's frame. */
    public static boolean battleStateInStep() {
        return Engine.session() != null;
    }

    // ------------------------------------------------------------ the step's two parts (ADR 0005, SOS-38)

    /**
     * The step enters a part: 0 the city part, 1 the world part. Between them, every 30 steps, the city part takes its
     * report for 30 steps later; the world part then reads the report due now (the first one is taken at once), and
     * first applies its inputs. The world part takes a random stream of its own, seeded from the seed and the step, so
     * the city's draws on this PC never shift the world's.
     */
    public static void stepPart(int part) {
        Session s = Engine.session();
        if (part == StepParts.WORLD_PART) {
            long step = s.clock.step();
            if (!s.ownCity && s.humans().length > 1) {
                throw new IllegalStateException("SOSDET: " + s.humans().length + " humans need own-city mode: each"
                        + " human's city runs on its own PC");
            }
            // in a battle the world stands still (spec §4) and no city runs: no reports are taken or read (plan 0006)
            boolean battleRuns = s.battle != null && !s.battle.awaiting;
            if (!battleRuns && !s.spectating() && s.reports(s.localHuman).current() == null
                    && !s.reports(s.localHuman).pending()) {
                s.takeReport(step, step);
            }
            if (!battleRuns && Reports.takenAt(step) && !s.frozen(s.localHuman) && !s.spectating()) {
                s.takeReport(step, s.reportAppliesAt(step)); // a viewer takes none: its city is unloaded (SOS-82)
            }
            s.reportStepSeen(step, battleRuns); // the other humans' PCs, by the same rule (SOS-166)
            s.part = part;
            s.streams.reseed(s.worldSeed(step));
            s.streams.worldPart(true);
            localGenerate(s, step); // a local battle's PC generates its battle at the freeze step (SOS-93)
            s.localAfter(step); // the step after a local battle's result: vanilla's after-battle on every PC
            s.assaultResolve(step); // an assault whose views have all thawed: its outcome reaches the world (SOS-92 B)
            s.assaultTermsDue(step); // a taken throne whose attacker didn't choose in time: the default terms (SOS-92 D)
            if (!battleRuns) {
                s.dueWithoutReports();
                s.retireDue(); // first: a removed human's report is read no more (SOS-66)
            }
            int[] humans = battleRuns ? Session.NO_ARMIES : s.humans();
            for (int h : humans) {
                if (s.retired(h) || s.removing[h] && s.reports(h).current() == null && !s.reports(h).pending()) {
                    continue; // removed, or being removed after a load: it sends no report (SOS-66)
                }
                if (s.iced(h) && s.reports(h).current() == null && !s.reports(h).pending()) {
                    s.restoreFrozen(h); // after a load: no PC sends it again, the world save holds it (SOS-193)
                }
                s.currentHuman = h; // a report's inputs act for its own human
                s.reports(h).applyDue(step, s.inputApplier());
                if (s.reports(h).current() == null) {
                    throw new IllegalStateException("SOSDET: no city report of the human in slot " + h + " for step " + step
                            + (h == s.localHuman ? " from PC " + s.reportsFrom : ""));
                }
            }
            s.currentHuman = s.living;
            s.ai().worldPart();
            if (!battleRuns && s.plans().inGame()) { // unit tests have no game
                sosdet.game.GameStations.get().endDue(); // after the commands: the armies stationed no more (SOS-233)
            }
            if (s.pvpEngageAt == step && s.worldPrompt instanceof SallyLayout.Ask) { // the allies answered, or time ran out (SOS-232)
                sallyAskEngage(s);
            } else if (s.pvpEngageAt == step && s.worldPrompt != null) { // both humans answered, or time ran out (SOS-83)
                sosdet.game.cmd.WorldBattles.pvpEngage();
            }
            // after the world's commands: an answer given at this step comes first (SOS-45)
            if (s.promptTimer.step(s.clock.stepSeconds(), s.clock.agreedSpeed()) && s.worldPromptTimeout != null) {
                s.currentHuman = s.worldPromptHuman; // as the human asked, whose answer it stands in for (SOS-46)
                s.worldPromptTimeout.run();
                s.currentHuman = s.living;
            }
            return;
        }
        s.part = part;
    }

    /** True in own-city mode (ADR 0005 §1): the hash leaves this PC's city out, the player's credits included. */
    public static boolean ownCity() {
        Session s = Engine.session();
        return s != null && s.ownCity;
    }

    /** True when {@code pc} is this PC (the player who gave a command or order). */
    public static boolean localPc(int pc) {
        Session s = Engine.session();
        return s != null && pc == s.ai().localPc();
    }

    /**
     * Whether a city command PC {@code pc} gave applies here: always in co-op; an own city's only on its own PC, and on
     * a PC viewing that city (SOS-82).
     */
    public static boolean cityCommandHere(int pc) {
        Session s = Engine.session();
        // in a battle every PC runs the battle PC's game, so its commands apply everywhere (plan 0006); a local battle's
        // tape holds only its commanders' orders, an ally's too, applied alike on its PC and its watchers' (SOS-167)
        return s == null || !s.ownCity || pc == s.cityPc() || s.battle != null && !s.battle.awaiting
                || s.ai().applyingTaped();
    }

    /**
     * Whether a division's, an artillery piece's or a placement's change from PC {@code pc} applies here: the general's
     * always, as before; a player's order as a city command, only in that player's own city (SOS-209: a muster in one
     * city mustered the same division in every city, and in a viewer's copy of another's).
     */
    public static boolean cityOrderHere(int pc) {
        return pc == sosdet.ai.AiEntry.AI || cityCommandHere(pc);
    }

    /** A city view's start or end in the log, at its step (SOS-82). */
    public static void viewEntry(long step, int viewer, int owner, int ownerPc) {
        Engine.session().viewEntry(step, viewer, owner, ownerPc);
    }

    /** True when the resource updates in this part of the step. */
    public static boolean updatesIn(GameResource r, int part) {
        Session s = Engine.session();
        if (s != null && part == StepParts.CITY && s.spectating() && s.viewing() == null) {
            return StepParts.worldClock(r); // a spectator's old city stays loaded and never runs (SOS-111)
        }
        return StepParts.updatesIn(r, part);
    }

    /** True when the resource's once-per-step work runs at the start of this part. */
    public static boolean afterTickIn(GameResource r, int part) {
        Session s = Engine.session();
        if (s != null && part == StepParts.CITY && s.spectating() && s.viewing() == null) {
            return StepParts.worldClock(r) && StepParts.afterTickIn(r, part);
        }
        return StepParts.afterTickIn(r, part);
    }

    /** True in a session's city part: a resource that runs in both parts does its city half. */
    public static boolean cityPart() {
        Session s = Engine.session();
        return s != null && s.part == StepParts.CITY;
    }

    /** True for a resource's city half: in the city part, or always without a session. */
    public static boolean cityHalf() {
        Session s = Engine.session();
        return s == null || s.part == StepParts.CITY;
    }

    /** True for a resource's world half: in the world part, or always without a session. */
    public static boolean worldHalf() {
        Session s = Engine.session();
        return s == null || s.part == StepParts.WORLD_PART;
    }

    /** True when the event with this save key runs in the current part (always without a session). */
    public static boolean eventRuns(String key) {
        Session s = Engine.session();
        return s == null || (s.part == StepParts.WORLD_PART) == StepParts.worldEvent(key);
    }

    // ------------------------------------------------------------ the humans (ADR 0004, SOS-46)

    /**
     * {@code FACTIONS.player()}: slot 0's Player without a session; in one, this PC's human, and in the world part the
     * human the world is working on. While a game loads, before its humans are in their slots, it is slot 0's.
     */
    public static Player player(Player first) {
        Session s = Engine.session();
        if (s == null) {
            return first;
        }
        int slot = s.humanNow();
        if (slot == 0) {
            return first;
        }
        Faction f = FACTIONS.getByIndex(slot);
        if (f instanceof Player) {
            return (Player) f;
        }
        if (s.loading) {
            return first;
        }
        throw new IllegalStateException("SOSDET: slot " + slot + " is this PC's or the current human, but no human (ADR 0004)");
    }

    /**
     * The human whose fog of war this PC shows (SOS-197): this PC's own, also in the world part, where
     * {@code FACTIONS.player()} is the human the step works on; a spectator's, the living human the game reads as
     * (SOS-111). {@code first}, slot 0's, without a session and while a game loads.
     */
    public static Player seer(Player first) {
        Session s = Engine.session();
        if (s == null || s.loading || s.localHuman <= 0) {
            return first;
        }
        Faction f = FACTIONS.getByIndex(s.spectators[s.localHuman] ? s.living : s.localHuman);
        return f instanceof Player ? (Player) f : first;
    }

    /**
     * Whether a game message sent now is this PC's player's to see (SOS-89): {@code FACTIONS.player()} at the send is
     * this PC's human. The world part runs every human's raids, events and diplomacy on every PC, each with its human
     * current, and a viewer's PC runs the viewed city: their messages are for another PC's player. Without a session,
     * and while a game loads, every message is.
     */
    public static boolean messageHere() {
        Session s = Engine.session();
        return s == null || s.loading || s.humanNow() == s.localHuman;
    }

    /**
     * Patch 16, a message sent to this PC's player: in its local battle no popup opens, as vanilla's battle view shows
     * none, but the load back would lose the message: {@code back} puts it in the list of the game loaded back, with no
     * popup (spec section 8).
     */
    public static void localMessage(Runnable back) {
        Session s = Engine.session();
        if (s != null && s.localHere() != null) {
            s.localMessages.add(back);
        }
    }

    /** {@link #newsHumans}: no human to set, the site sends as it is. */
    private static final int[] NEWS_AS_IT_IS = {-1};

    /**
     * World news (SOS-99): a message vanilla sends its player about the world, whoever caused it: an NPC's capital moved
     * after a conquest, a realm that collapsed near the player, a war between neighbours. Every PC runs the world part,
     * and a message shows only on the PC whose human is current at the send ({@link #messageHere}, SOS-89), so such news
     * reached one player only. In the world part the site now sends once for each human, that human current
     * ({@link #newsAs}), so its own conditions (a neighbour of that human's) decide; each PC shows its own human's.
     * Elsewhere, and without a session, the site sends once, as it is. Rare events: the list is made per call.
     */
    public static int[] newsHumans() {
        Session s = Engine.session();
        if (s == null || s.part != StepParts.WORLD_PART) {
            return NEWS_AS_IT_IS;
        }
        int[] all = s.humans();
        int n = 0;
        for (int h : all) {
            if (!retired(h)) {
                n++;
            }
        }
        int[] out = new int[n];
        n = 0;
        for (int h : all) {
            if (!retired(h)) {
                out[n++] = h;
            }
        }
        return out;
    }

    /** {@link #newsHumans}: makes {@code slot} the current human and returns the one before; -1 changes nothing. */
    public static int newsAs(int slot) {
        if (slot < 0) {
            return -1;
        }
        return currentHumanSwap(slot);
    }

    /** True when the world part runs every human's world half: in a session; without one only slot 0's, as in vanilla. */
    public static boolean everyHuman() {
        return Engine.session() != null;
    }

    /**
     * The human of PC {@code pc}: the one its world commands act for (ADR 0004); slot 0 for a PC the mod hasn't set
     * while the game has one human.
     */
    public static int humanOf(int pc) {
        Session s = Engine.session();
        if (s == null) {
            return 0;
        }
        int h = pc < 0 || pc >= s.pcHumans.length ? -1 : s.pcHumans[pc];
        if (h >= 0) {
            return h;
        }
        if (s.humans().length > 1) {
            throw new IllegalStateException("SOSDET: PC " + pc + " has no human; set each PC's with pcHuman (ADR 0004)");
        }
        return 0;
    }

    /**
     * This PC's human: the one whose banner draft and profile this PC's player edits (SOS-78); -1 without a session, or
     * when several humans share this PC and none is set for it.
     */
    public static int localHuman() {
        Session s = Engine.session();
        if (s == null) {
            return -1;
        }
        int pc = s.ai().localPc();
        int h = pc < 0 || pc >= s.pcHumans.length ? -1 : s.pcHumans[pc];
        return h >= 0 ? h : s.humans().length > 1 ? -1 : 0;
    }

    /**
     * The human slots, in slot order: slot 0 alone without a session. Not to be changed. A removed human keeps its
     * slot, so every human keeps its place and slices; each per-human loop skips it ({@link #retired}, SOS-66).
     */
    public static int[] humanSlots() {
        Session s = Engine.session();
        return s == null ? FIRST_HUMAN : s.humans();
    }

    /**
     * True for the slot of a removed human or a frozen one (SOS-66, SOS-193): vanilla's per-human world updates (its
     * diplomacy, raids, opinions, rebellions, garrison) run nothing for it. Per human and step: no allocation.
     */
    public static boolean dormant(int slot) {
        if (retired(slot)) {
            return true;
        }
        Session s = Engine.session();
        if (s == null || slot < 0 || slot >= Session.SLOTS) {
            return false;
        }
        // while a game loads, the session's lists are the old game's: the loaded flags are read
        return s.loading ? sosdet.game.GameHumans.get().frozen().frozen(slot) : s.iced(slot);
    }

    /** True for the slot of a removed human (SOS-66): nothing runs for it. Per human and step: no allocation. */
    public static boolean retired(int slot) {
        Session s = Engine.session();
        if (s == null || slot < 0 || slot >= Session.SLOTS) {
            return false;
        }
        // while a game loads, the session's lists are the old game's: the loaded flags are read (their section loads first)
        return s.loading ? sosdet.game.GameHumans.get().retired(slot) : s.retired(slot);
    }

    /**
     * True for a frozen human's faction (SOS-193): its armies stand still, with their supplies and stats, and vanilla's
     * upkeep, training, ageing and desertion skip them. Per army and world update: no allocation.
     */
    public static boolean frozenFaction(Object faction) {
        Session s = Engine.session();
        if (s == null || faction == null) {
            return false;
        }
        s.humans();
        return s.anyIced && faction instanceof game.faction.player.Player
                && s.iced(((game.faction.Faction) faction).index());
    }

    /** As the host's removal entry applies, on every PC (SOS-66); {@code freeze}: it freezes the human (SOS-193). */
    public static void humanRemoved(int slot, boolean freeze) {
        Engine.session().humanRemoved(slot, freeze);
    }

    /**
     * As the world save is written: the report the world reads now of the human in {@code slot}, frozen or playing, and
     * the world's open changes to it, {report, ledger}; null with no session or no report, when the section keeps what
     * it loaded (SOS-193).
     */
    public static byte[][] frozenReportOut(int slot) {
        Session s = Engine.session();
        if (s == null || s.reports(slot).current() == null) {
            return null;
        }
        return new byte[][] {s.reports(slot).current().toBytes(), s.reports(slot).ledgerOut()};
    }

    /**
     * As a save is written: what this PC's own city sent that no world has applied yet; null with no session, or while a
     * battle runs or this PC runs another player's city, whose saves are the engine's own.
     */
    public static byte[] inFlightOut() {
        Session s = Engine.session();
        return s == null || !s.ownCity || s.battle != null || s.localRuns() || s.cityHuman() != s.localHuman ? null : s.inFlightOut();
    }

    /**
     * The most humans a game holds (slot 0's Player and the spares): the size of every per-human slice the game keeps
     * (relations, events, raids, distances; SOS-46 M3 to M5). Slice 0 is slot 0's, the game's own fields.
     */
    public static final int HUMANS_MAX = sosdet.game.GameHumans.SPARES + 1;

    /**
     * The slice a per-human value reads now: the ordinal (0 to {@link #HUMANS_MAX}-1, in slot order) of the human
     * {@code FACTIONS.player()} is, so in the world part the current human's and elsewhere this PC's human's (or the
     * one {@link Engine#asHuman} reads as). 0 without a session, and while a game loads (SOS-46).
     */
    public static int humanIndex() {
        Session s = Engine.session();
        return s == null ? 0 : s.ordinal(s.humanNow());
    }

    /** The slice of the human {@code faction} (a Player in a slot): its ordinal among the human slots (SOS-46). */
    public static int humanIndex(Object faction) {
        if (!(faction instanceof Player)) {
            throw new IllegalArgumentException("SOSDET: " + faction + " is no human (ADR 0004)");
        }
        int slot = ((Player) faction).index();
        Session s = Engine.session();
        if (s != null) {
            return s.ordinal(slot);
        }
        int n = 0;
        for (int i = 0; i < slot; i++) {
            n += FACTIONS.getByIndex(i) instanceof Player ? 1 : 0;
        }
        return n;
    }

    /**
     * The slot of the human with the most regions, the first in slot order on a tie: the world's NPC events (wars and
     * expansion between NPCs) measure "the player" by it (SOS-46 M4). Slot 0 without a session and with one human.
     */
    public static int largestHuman() {
        int[] hs = humanSlots();
        if (hs.length == 1) {
            return hs[0];
        }
        int best = hs[0];
        int most = -1;
        for (int slot : hs) {
            int n = FACTIONS.getByIndex(slot).realm().regions();
            if (n > most) {
                most = n;
                best = slot;
            }
        }
        return best;
    }

    /**
     * The slot {@code FACTIONS.player()} is now: in the world part the current human, elsewhere this PC's human (a viewed
     * city's owner while this PC views it); 0 without a session ({@code sosdet.ext.Humans.current}, engine ADR 0006).
     */
    public static int humanNow() {
        Session s = Engine.session();
        return s == null ? 0 : s.humanNow();
    }

    /** The world part works on the human in {@code slot} (its own world half), or on the first human again (slot 0). */
    public static void currentHuman(int slot) {
        Session s = Engine.session();
        if (s != null) {
            s.currentHuman = slot == 0 ? s.living : slot;
        }
    }

    /** Whether the human in {@code slot} was eliminated and watches (SOS-111). */
    public static boolean spectator(int slot) {
        Session s = Engine.session();
        return s != null && s.spectators[slot];
    }

    /**
     * The world part works on the human in {@code slot} for one call into the game: returns the human it worked on
     * before, to give back with a second call (nesting-safe inside the per-human loops and a command's apply). Without
     * a session nothing changes and it returns 0. Outside the world part the value is not read ({@code FACTIONS.player()}
     * is this PC's human there), and the second call puts it back (SOS-46).
     */
    public static int currentHumanSwap(int slot) {
        Session s = Engine.session();
        if (s == null) {
            return 0;
        }
        int before = s.currentHuman;
        s.currentHuman = slot;
        return before;
    }

    /** As {@link #currentHumanSwap(int)}, for a faction: a human's slot; for one that is no human it stays as it is. */
    public static int currentHumanSwap(Object faction) {
        Session s = Engine.session();
        if (s == null) {
            return 0;
        }
        int before = s.currentHuman;
        if (faction instanceof Player) {
            s.currentHuman = ((Player) faction).index();
        }
        return before;
    }

    /**
     * True for a human whose capital is besieged (mod spec §9, SOS-92): the market brings it nothing and takes nothing
     * from it, from NPCs or other humans. World state, the same on every PC. Per good and trade partner: no allocation.
     */
    public static boolean humanBlockaded(Object faction) {
        return Engine.session() != null && faction instanceof Player
                && sosdet.game.GameHumans.get().sieges().book().besieged(((Player) faction).index());
    }

    /** True when the world part's faction updater runs this faction: no human's own in a session. */
    public static boolean worldUpdatesFaction(Object faction) {
        return Engine.session() == null || StepParts.worldUpdatesFaction(faction);
    }

    /**
     * The city part runs the player's own faction update on a clock of its own: the time to pass when one is due
     * this step ({@code period} of game time since the last), else 0.
     */
    public static double playerUpdateDue(double ds, double period) {
        Session s = Engine.session();
        s.playerUpdateAcc += ds;
        if (s.playerUpdateAcc < period) {
            return 0;
        }
        s.playerUpdateAcc -= period;
        return period;
    }

    // ------------------------------------------------------------ the city report (ADR 0005 §2, SOS-38)

    /**
     * True in a session's world part: a city value it reads comes from the city's report, not the live city. Outside
     * the step (the UI) and in the city part the live city is read.
     */
    public static boolean reportRead() {
        Session s = Engine.session();
        return s != null && s.part == StepParts.WORLD_PART;
    }

    /**
     * {@code Boostable.get} on a person (SOS-121): their race's value alone, not one read through this PC's player, where
     * every PC must draw the same: the world part, and a world edit every PC makes between steps (SOS-216: a hot-join's
     * carve made a new NPC's court with this PC's player's religion weights, and the PCs' worlds differed at once).
     */
    public static boolean personBoostByRace() {
        Session s = Engine.session();
        return s != null && (s.part == StepParts.WORLD_PART || s.editingWorld);
    }

    /**
     * {@code WDivStored}'s men, race and kit (B4): read from the city's report in the world part and in a world resync's
     * load, which counts the soldiers away as the world part would (on a follower the live city is another city).
     */
    public static boolean divReport() {
        Session s = Engine.session();
        return s != null && (s.part == StepParts.WORLD_PART || s.worldLoading);
    }

    /** True on a follower: this PC's world reads another PC's city, whose world armies and soldiers they are (SOS-38). */
    public static boolean follower() {
        Session s = Engine.session();
        return s != null && s.reportsFrom >= 0;
    }

    /**
     * The world resyncs loaded so far (0 with no session): a game cache made from the world, with a window or a scale
     * the load leaves standing, starts again when this changes, on every PC at the same step (SOS-32).
     */
    public static int worldLoads() {
        Session s = Engine.session();
        return s == null ? 0 : s.worldLoads;
    }

    public static double reportD(Field f, int i) {
        return Engine.session().reports().value(f, i);
    }

    /** A value of the human in {@code human}, from its report, whichever human the world part works on (ADR 0004). */
    public static double reportD(int human, Field f, int i) {
        return Engine.session().reports(human).value(f, i);
    }

    /**
     * In the world part: mod report value {@code i} (its place among the report's mod values) of the human in
     * {@code slot}, from that human's report that applies now (engine ADR 0006).
     */
    public static double modReport(int slot, int i) {
        return Engine.session().reports(slot).current().mod(i);
    }

    /** A mod's city sends {@code amount} of crossing counter {@code i} to the world (engine ADR 0006). */
    public static void modCrossing(sosdet.ext.ModCrossing c, int i, long amount) {
        Session s = Engine.session();
        if (s == null) {
            sosdet.game.GameHumans.get().mods().cross(c, i, amount, true, FACTIONS.player().index());
            return;
        }
        if (!s.streams.inStep() || s.part == StepParts.WORLD_PART) {
            throw new IllegalStateException("SOSDET: " + c + " sent from " + (s.streams.inStep() ? "the world part" :
                    "outside the step") + ": a crossing goes from city code in the step to the world");
        }
        sosdet.game.GameHumans.get().mods().cross(c, i, amount, false, -1);
    }

    /** {@code PCredits.getD} in the world part: the treasury of the human it is, from its report (ADR 0004). */
    public static double reportCredits(PCredits c) {
        Session s = Engine.session();
        return s.reports(creditsOwner(s, c)).value(Field.CREDITS, 0);
    }

    public static double reportD(Field f, int i, int j) {
        return Engine.session().reports().value(f, i, j);
    }

    /** As {@link #reportD(Field, int, int)}, from the report of the human in {@code human} (ADR 0004). */
    public static double reportD(int human, Field f, int i, int j) {
        return Engine.session().reports(human).value(f, i, j);
    }

    public static int reportI(Field f, int i) {
        return (int) reportD(f, i);
    }

    public static int reportI(Field f, int i, int j) {
        return (int) reportD(f, i, j);
    }

    /** As {@link #reportI(Field, int)}, from the report of the human in {@code human} (ADR 0004). */
    public static int reportI(int human, Field f, int i) {
        return (int) reportD(human, f, i);
    }

    public static int reportI(int human, Field f, int i, int j) {
        return (int) Engine.session().reports(human).value(f, i, j);
    }

    public static boolean reportB(Field f, int i) {
        return reportD(f, i) != 0;
    }

    /**
     * In the world part: the player's value of a boost value, from the report. One the report has no slot for (a
     * booster added after the report's layout was made) is read live and counted in {@link Stats#reportMisses}.
     */
    public static double reportBoost(BValue v) {
        return boostOf(v, FACTIONS.player().index());
    }

    /** As {@link #reportBoost(BValue)}, on the human {@code f}: from that human's report (ADR 0004). */
    public static double reportBoost(BValue v, Faction f) {
        return boostOf(v, f instanceof Player ? f.index() : FACTIONS.player().index());
    }

    // by slot, so this class's verification never loads the game's faction types (the tests run without the game)
    private static double boostOf(BValue v, int of) {
        Session s = Engine.session();
        int human = s.reportedHuman(of);
        int i = s.city().indexOf(Field.BOOST, v);
        if (i >= 0) {
            return s.reports(human).current().get(Field.BOOST, i);
        }
        if (!sosdet.game.cmd.Debug.everyPc(v)) { // a debug booster is every PC's alike, read live (plan 0024)
            s.reportMiss(v);
        }
        return v.vGet((Player) FACTIONS.getByIndex(human));
    }

    /**
     * In the world part: a boost value on the city's population class ({@code HCLASS_RACE.clP()}), from the report. As
     * {@link #reportBoost}, one without a slot is read live and counted in {@link Stats#reportMisses}.
     */
    public static double reportBoostClP(BValue v) {
        Session s = Engine.session();
        int i = s.city().indexOf(Field.BOOST, v);
        if (i >= 0) {
            return s.reports().current().get(Field.BOOST_CLP, i);
        }
        if (!sosdet.game.cmd.Debug.everyPc(v)) { // a debug booster is every PC's alike, read live (plan 0024)
            s.reportMiss(v);
        }
        return v.vGet(HCLASS_RACE.clP());
    }

    /**
     * Army 1 of a battle between two humans ({@link #battleArmy1Human} not null): a boost value of the other human, from
     * its report at Engage. One the report has no slot for counts as a miss and is 0, the same on every PC (SOS-83).
     */
    public static double army1Boost(BValue v) {
        return army1Report(v, Field.BOOST);
    }

    /** As {@link #army1Boost}, on the other human's city population class ({@link Field#BOOST_CLP}). */
    public static double army1BoostClP(BValue v) {
        return army1Report(v, Field.BOOST_CLP);
    }

    /** A boost value of the human {@code owner} in the battle, from their report at Engage (SOS-118). */
    public static double ownerBoost(BValue v, int owner) {
        return ownerReport(v, Field.BOOST, owner);
    }

    /** As {@link #ownerBoost}, on that human's city population class. */
    public static double ownerBoostClP(BValue v, int owner) {
        return ownerReport(v, Field.BOOST_CLP, owner);
    }

    private static double ownerReport(BValue v, Field f, int owner) {
        Session s = Engine.session();
        int i = s.city().indexOf(Field.BOOST, v);
        if (i >= 0) {
            return s.roster().reports[s.roster().commander(owner)].get(f, i);
        }
        s.reportMiss(v);
        return 0;
    }

    private static double army1Report(BValue v, Field f) {
        Session s = Engine.session();
        int i = s.city().indexOf(Field.BOOST, v);
        if (i >= 0) {
            return s.battle.otherReport.get(f, i);
        }
        s.reportMiss(v);
        return 0;
    }

    /** A faction value's value: a human's from its report in the world part, otherwise the game's own. */
    public static <T> double reportValue(Value<T> v, T t) {
        if (reportRead() && t instanceof Player) {
            Session s = Engine.session();
            int i = s.city().indexOf(Field.VALUE, v);
            if (i >= 0) {
                return s.reports(((Player) t).index()).current().get(Field.VALUE, i);
            }
            s.reportMiss(v);
        }
        return v.d.getD(t);
    }

    /**
     * An unlock of a tech, level or title ({@code Lockers}) on something a human owns: that human's from its report in
     * the world part, otherwise the game's own. It reads the city's tech, level and titles, which on another PC are
     * that PC's (SOS-32). A person's has no slot: in own-city mode or with several humans the world part takes it as
     * unlocked, the same on every PC, since a human's people live in that human's city (SOS-46). Any other without a slot is read live and counted in
     * {@link Stats#reportMisses}.
     */
    public static <T> double reportUnlock(Locker<T> l, DOUBLE_O<T> v, T t) {
        if (reportRead()) {
            int h = GameReport.ownerHuman(t);
            if (h >= 0) {
                Session s = Engine.session();
                int i = s.city().indexOf(Field.UNLOCK, l);
                if (i >= 0) {
                    return s.reports(h).current().get(Field.UNLOCK, i);
                }
                if (GameReport.person(t) && (s.ownCity || s.humans().length > 1)) {
                    return 1; // co-op with one human reads it live, as before: every PC has the same city
                }
                s.reportMiss(l);
            }
        }
        return v.getD(t);
    }

    // ------------------------------------------------------------ transactions (ADR 0005 §3, SOS-38)

    /**
     * In the world part: a new transaction of this kind for the current human, queued for the step's city tail. Null
     * anywhere else: the caller changes the city at once, as in vanilla (the city part, the tail itself, the UI, no
     * session).
     */
    private static Txn toCity(TxnKind kind) {
        Session s = Engine.session();
        return s == null ? null : toCity(kind, s.currentHuman);
    }

    /** In the world part: a transaction for the city of the human in {@code human}; null elsewhere. */
    private static Txn toCity(TxnKind kind, int human) {
        Session s = Engine.session();
        if (s == null || s.part != StepParts.WORLD_PART) {
            return null;
        }
        Txn t = s.txns.add(s.clock.step());
        t.kind = kind;
        t.human = human;
        return t;
    }

    /** The human whose treasury {@code c} is; the current human for one no human has. */
    private static int creditsOwner(Session s, PCredits c) {
        for (int h : s.humans()) {
            if (((Player) FACTIONS.getByIndex(h)).credits() == c) {
                return h;
            }
        }
        return s.currentHuman;
    }

    /**
     * {@code PBuyer.addReserve}: true when queued. The world part reads the credits paid and the goods queued at once,
     * through the report's ledger.
     */
    public static boolean buyerReserve(PBuyer b, int amount, TRADE_TYPE type, int price, Faction seller) {
        Txn t = toCity(TxnKind.BUYER_RESERVE);
        if (t == null) {
            return false;
        }
        t.a = b;
        t.b = type;
        t.c = seller;
        t.i = amount;
        t.j = price;
        Session s = Engine.session();
        long step = s.clock.step();
        Reports r = s.reports(t.human);
        r.change(step, Field.CREDITS, 0, -price);
        r.change(step, Field.QUEUED, b.tradable.index(), 0, amount);
        r.change(step, Field.QUEUED, b.tradable.index(), type.index + 1, amount);
        s.transfers.record(step, t.id(), t.human, TransferLog.Kind.BOUGHT, b.tradable.index(), amount, price, type.index,
                seller == null ? -1 : seller.index());
        return true;
    }

    /** {@code PBuyer.addDeliver}: true when queued. The goods stay queued, so the ledger has nothing to add. */
    public static boolean buyerDeliver(PBuyer b, int amount, TRADE_TYPE type) {
        Txn t = toCity(TxnKind.BUYER_DELIVER);
        if (t == null) {
            return false;
        }
        t.a = b;
        t.b = type;
        t.i = amount;
        Session s = Engine.session();
        s.transfers.record(s.clock.step(), t.id(), t.human, TransferLog.Kind.DELIVERED, b.tradable.index(), amount, 0,
                type.index, -1);
        return true;
    }

    /** {@code PSeller.remove}: true when queued. The world part reads the credits paid and the goods promised at once. */
    public static boolean sellerRemove(PSeller p, int amount, TRADE_TYPE type, int price, Faction buyer) {
        Txn t = toCity(TxnKind.SELLER_REMOVE);
        if (t == null) {
            return false;
        }
        t.a = p;
        t.b = type;
        t.c = buyer;
        t.i = amount;
        t.j = price;
        Session s = Engine.session();
        long step = s.clock.step();
        Reports r = s.reports(t.human);
        r.change(step, Field.CREDITS, 0, price);
        r.change(step, Field.PROMISED, p.type.index(), 0, amount);
        r.change(step, Field.PROMISED, p.type.index(), type.index + 1, amount);
        s.transfers.record(step, t.id(), t.human, TransferLog.Kind.SOLD, p.type.index(), amount, price, type.index,
                buyer == null ? -1 : buyer.index());
        if (type == TRADE_TYPE.trade && buyer instanceof Player) {
            HumanDeals.traded(t.human, buyer.index(), p.type.index(), amount, price); // market trade between humans (SOS-135)
        }
        return true;
    }

    /**
     * {@code WArmy.update} and {@code OpsStance.tresPass}: true when an army in the land of a faction with {@code stance}
     * to its owner costs no trespassing opinion. Vanilla spares allies only; every stance with transit is spared, so
     * colleagues and vassals too (owner, 2026-11-04; SOS-141). A stance's own flag: the same on every PC.
     */
    public static boolean noTrespass(game.faction.diplomacy.DipStance stance) {
        return stance.transit;
    }

    /**
     * {@code UIProfileBonus}, game 71.94's difficulty editor: true with a session, where the editor neither applies its
     * changes (a click would change this PC's bonuses only, with no command) nor previews them (the preview flips the
     * bonuses' switch from the UI). A session's difficulty is set in the lobby (owner, 2026-12-11).
     */
    public static boolean bonusEditorLocked() {
        return Engine.session() != null;
    }

    /**
     * {@code PBonusSetting.load}: whether a save's difficulty mode must add its boosts again. Game 71.44 kept the mode's
     * boosts out of the saved list and re-applied the mode at every load; 71.94 saves them and re-applies nothing, so a
     * 71.44 campaign would load with the mode's name and without its difficulty (owner, 2026-12-11). True for a mode with
     * no saved boosts, and for any mode in a save from before 71.45. The save's own values: the same on every PC.
     */
    public static boolean oldDifficultyMode(int savedBoosts, String mode) {
        return oldDifficultyMode(savedBoosts, mode, game.GAME.version());
    }

    static boolean oldDifficultyMode(int savedBoosts, String mode, int saveVersion) {
        if (mode.isEmpty()) {
            return false;
        }
        return savedBoosts == 0 || saveVersion < game.VERSION.version(71, 45);
    }

    /**
     * {@code WArmyTreaty}, game 71.94's route cost and warning: true when an army of {@code mover} crossing the land of
     * {@code land} counts as trespassing. Never another human's land (players at peace pass freely, the mod's spec
     * section 6, Passage; at war it is no trespass either), nor a faction whose stance gives passage ({@link
     * #noTrespass}). The army's own stances, whichever human is current: the same on every PC.
     */
    public static boolean trespasses(game.faction.Faction mover, game.faction.Faction land) {
        if (land instanceof game.faction.player.Player) {
            return false;
        }
        return !noTrespass(game.faction.diplomacy.DIP.get(mover, land));
    }

    /**
     * {@code OpsStance.setNewStance}, after it sets the stance: the change between {@code FACTIONS.player()} (the current
     * human in the world part) and {@code npc} is the human's own, so it is no break by the NPC (SOS-227).
     */
    public static void stanceMadeByHuman(game.faction.npc.FactionNPC npc) {
        sosdet.game.GameHumans.get().breaks().book().madeByHuman(FACTIONS.player().index(), npc.index());
    }

    /**
     * {@code OpsStance.betrayalD}: true when a war {@code FACTIONS.player()} declares on {@code npc} costs no betrayal:
     * the NPC lowered their stance last, and left them {@code neutral}. A war on an NPC that broke its treaties with this
     * human costs none; a treaty the human broke first costs vanilla's (owner, 2026-11-18; SOS-227). Every game, single
     * player too. World state: the same on every PC.
     */
    public static boolean warIsFree(game.faction.npc.FactionNPC npc, boolean neutral) {
        return sosdet.game.GameHumans.get().breaks().book().warIsFree(FACTIONS.player().index(), npc.index(), neutral);
    }

    /**
     * {@code DipWarPlayer.validEnemy} and {@code validProxy}, in the slice of {@code human}: true when {@code f} is the
     * vassal of another human who is {@code human}'s trade partner, colleague or ally. It then demands nothing, starts
     * no war and works no harm against {@code human} (owner, 2026-11-05; SOS-146). Also {@code Stance.messDown}: its
     * court asks {@code human} no money to keep their stance and cancels none (owner, 2026-11-18; SOS-226).
     */
    public static boolean friendOfOverlord(Faction f, Faction human) {
        return Engine.session() != null && HumanDeals.friendOfOverlord(f, human);
    }

    /**
     * {@code TradeSorter.buy}: what reaches {@code seller} of a sale for which {@code buyer} paid {@code paid}, the
     * seller's own price being {@code asked} and the buyer's tariff {@code cut}. Between humans the toll is lost: it pays
     * the caravan, so the seller gets its price less the tariff (owner, 2026-11-04; SOS-138). From an NPC, as vanilla,
     * the seller gets what was paid.
     */
    public static int sellerGets(Faction buyer, Faction seller, int paid, int asked, int cut) {
        return buyer instanceof Player && seller instanceof Player ? asked - cut : paid - cut;
    }

    /**
     * {@code TradeSorter.buy}, a purchase by {@code buyer} from {@code seller} at {@code price}: the buyer's tariff of it
     * when both are humans, which the seller doesn't get and the buyer's treasury does; otherwise 0 (SOS-77).
     */
    public static int tariffCut(Faction buyer, Faction seller, int price) {
        return HumanDeals.tariffCut(buyer, seller, price);
    }

    /** {@code PCredits.inc}: true when queued. The treasury counts whole credits ({@code CredHistory}), as here. */
    public static boolean credits(PCredits c, double amount, CTYPE type) {
        Txn t = toCity(TxnKind.CREDITS);
        if (t == null) {
            return false;
        }
        t.a = c;
        t.b = type;
        t.d = amount;
        Session s = Engine.session();
        t.human = creditsOwner(s, c);
        s.reports(t.human).change(s.clock.step(), Field.CREDITS, 0, (int) amount);
        s.transfers.record(s.clock.step(), t.id(), t.human, TransferLog.Kind.MONEY, -1, amount, 0, type.ordinal(), -1);
        return true;
    }

    /** {@code PCredits.inc} for traded goods: true when queued. */
    public static boolean credits(PCredits c, double amount, CTYPE type, TRADABLE res, int resAm) {
        Txn t = toCity(TxnKind.CREDITS_TRADE);
        if (t == null) {
            return false;
        }
        t.a = c;
        t.b = type;
        t.c = res;
        t.d = amount;
        t.i = resAm;
        Session s = Engine.session();
        t.human = creditsOwner(s, c);
        s.reports(t.human).change(s.clock.step(), Field.CREDITS, 0, (int) amount);
        s.transfers.record(s.clock.step(), t.id(), t.human, TransferLog.Kind.MONEY_FOR_GOODS, res.index(), amount, resAm,
                type.ordinal(), -1);
        return true;
    }

    /**
     * {@code WDivStoredAll.update} (C4): in the world part, the entry point a returning soldier takes is picked in the
     * city tail; this stands in for it and carries the pick's seed as its x.
     */
    public static COORDINATE entryLater(int seed) {
        return sosdet.game.GameTxns.entryLater(seed); // there, so the game types load only in a game
    }

    /**
     * {@code WDivStored.popSoldier} (C4): true when queued. The world part goes on to take the soldier out of their
     * division; the city tail brings a copy of them, as they were now, into the city at an entry point.
     */
    public static boolean soldierReturns(Induvidual t, int div, int entrySeed, int human) {
        Txn x = toCity(TxnKind.SOLDIER_RETURNS);
        if (x == null) {
            return false;
        }
        x.human = human; // the division's human, whose city takes them back (SOS-46)
        Induvidual copy = new Induvidual(t.hType(), t.race());
        copy.copyFrom(t);
        x.a = copy;
        x.i = div;
        x.j = entrySeed;
        return true;
    }

    /** {@code WDivStored.age} (C4): true when queued; the world part has taken the retiree out of their division. */
    public static boolean retiree(Induvidual i, int human) {
        Txn x = toCity(TxnKind.RETIREE);
        if (x == null) {
            return false;
        }
        x.human = human; // the division's human (SOS-46)
        x.a = i;
        return true;
    }

    /** {@code StatsRelations.setSoldier} (C5): the city's relation table; true when queued. */
    public static boolean relSoldier(Induvidual i, int storedId) {
        Txn x = toCity(TxnKind.REL_SOLDIER);
        if (x == null) {
            return false;
        }
        x.a = i;
        x.i = storedId;
        return true;
    }

    /** {@code StatsRelations.setDeath} (C5): true when queued. */
    public static boolean relDeath(Induvidual i, CAUSE_LEAVE cause) {
        Txn x = toCity(TxnKind.REL_DEATH);
        if (x == null) {
            return false;
        }
        x.a = i;
        x.b = cause;
        return true;
    }

    /** As {@link #relSoldier(Induvidual, int)}, for the city of the division's human (C26, SOS-46). */
    public static boolean relSoldier(Induvidual i, int storedId, int human) {
        Txn x = toCity(TxnKind.REL_SOLDIER);
        if (x == null) {
            return false;
        }
        x.human = human;
        x.a = i;
        x.i = storedId;
        return true;
    }

    /** As {@link #relDeath(Induvidual, CAUSE_LEAVE)}, for the city of the division's human (C26, SOS-46). */
    public static boolean relDeath(Induvidual i, CAUSE_LEAVE cause, int human) {
        Txn x = toCity(TxnKind.REL_DEATH);
        if (x == null) {
            return false;
        }
        x.human = human;
        x.a = i;
        x.b = cause;
        return true;
    }

    /** {@code StatsRelations.setHumanoid} (C5): true when queued. */
    public static boolean relHumanoid(Humanoid h) {
        Txn x = toCity(TxnKind.REL_HUMANOID);
        if (x == null) {
            return false;
        }
        x.a = h;
        return true;
    }

    /**
     * {@code WDivStoredAll.attach} (C1): true when queued. The city tail takes the division's supplies from its
     * stockpiles, as much as it has, and its next report gives them to the army (B2): the world asks, the city answers.
     */
    public static boolean armySupplies(WArmy a, int div) {
        Txn x = toCity(TxnKind.ARMY_SUPPLY_DIV);
        if (x == null) {
            return false;
        }
        x.a = a;
        x.i = div;
        return true;
    }

    /**
     * {@code ArmyTrainingInfo.RaceDiv.getNext} (SOS-234): true for a division of the city's army 0 that holds a stationed
     * ally's soldiers, which takes no recruits from the city. Per recruit search: no allocation.
     */
    public static boolean stationedDiv(game.battle.div.Div div) {
        Session s = Engine.session();
        return s != null && (s.battle == null || s.battle.awaiting) && !s.localRuns()
                && sosdet.game.GameHumans.get().stationedDivs().divs().stationed(div.index());
    }

    /**
     * Patch 98, the capitol's garrison ({@code RDMilitaryGar.WDivsCapitol}): a stationed ally's division in the host's
     * city isn't garrison (owner's session, 2026-11-19). The garrison sallies out with the host and the world counts it
     * as the host's; the ally's soldiers are their world army's, which joins the sally itself. The registry only, the
     * same through one loaded game. Per division: no allocation.
     */
    public static boolean stationedGarrison(game.battle.div.Div div) {
        return Engine.session() != null && div.army() == GAME.ARMIES().player()
                && sosdet.game.GameHumans.get().stationedDivs().divs().stationed(div.index());
    }

    /**
     * In the city tail (SOS-234): a stationed ally's division's dead and its soldiers' experience in the host's city reach
     * the world in the city's next report ({@code StationedDivs.Resolve}'s bytes).
     */
    public static void stationResolve(int owner, byte[] data) {
        Session s = inCityPart();
        if (s == null) {
            throw new IllegalStateException("SOSDET: a stationed division's survivors outside the city part");
        }
        s.cityInputs.add(new sosdet.report.Input(sosdet.report.InputKind.STATION_RESOLVE, owner, data));
    }

    /**
     * Whether a player's order from PC {@code pc} for division {@code div} of the city this PC runs applies here (-1 for
     * an order that names no division, such as artillery's). A battle's and a tape's always, as before; while this PC runs
     * a local battle, nothing else; the general's otherwise always.
     * A player's otherwise in the city they command in, on every PC that runs it alike (SOS-209):
     * <ul>
     * <li>a stationed ally's division in the host's city (SOS-234): its player's while their view of the city runs, and
     * the host's while that player gives them command (owner, 2026-11-19), in an assault too;
     * <li>in an assault, the defender's, and a viewer's the commanders table gave a division to (AiLog checked it);
     * <li>any other division: the city's own player's.
     * </ul>
     * The rule itself is {@link sosdet.game.station.StationOrders#applies}.
     */
    public static boolean divOrderHere(int pc, int div) {
        Session s = Engine.session();
        if (s == null || !s.ownCity || s.battle != null && !s.battle.awaiting || s.ai().applyingTaped()) {
            return true;
        }
        if (s.localRuns()) {
            return false; // its divisions and artillery are the battle's: only its tape orders them, never the log
        }
        if (pc == sosdet.ai.AiEntry.AI) {
            return true;
        }
        int owner = stationOwner(s, div);
        int ownerPc = owner < 0 ? -1 : s.pcOf(owner);
        boolean assault = s.assault != null && s.assault.started() && s.cityHuman() == s.assault.defender;
        return sosdet.game.station.StationOrders.applies(pc, s.cityPc(), ownerPc, ownerPc >= 0 && s.viewsCityHere(ownerPc),
                owner >= 0 && stationGranted(div), assault, assault && s.viewsCityHere(pc));
    }

    /**
     * Whether the command that applies now, on the artillery of army {@code army}, comes from a PC that commands it; its
     * PC claims an artillery it may. The same on every PC that runs the battle.
     */
    public static boolean artilleryCommandHere(int army) {
        Session s = Engine.session();
        return s == null || s.ai().artilleryAllowed(army);
    }

    /**
     * Inside the step, before the commanders table skips it (SOS-234): whether an order from {@code pc} for division
     * {@code div} is a stationed player's for its own soldiers in the city this PC runs, while their view of it runs.
     * Only the PCs that run that city can tell; elsewhere the order is skipped, which applies nowhere anyway, and the
     * table, the same everywhere, stays as it is.
     */
    public static boolean stationedOrderHere(int pc, int div) {
        Session s = Engine.session();
        if (s == null || !s.ownCity || s.battle != null && !s.battle.awaiting || s.localRuns()) {
            return false;
        }
        int owner = stationOwner(s, div);
        int ownerPc = owner < 0 ? -1 : s.pcOf(owner);
        return sosdet.game.station.StationOrders.passesTable(false, pc, ownerPc, ownerPc >= 0 && s.viewsCityHere(ownerPc));
    }

    /** The stationed player whose soldiers division {@code div} of the city this PC runs holds, or -1. No allocation. */
    private static int stationOwner(Session s, int div) {
        return div < 0 || !s.plans().inGame() ? -1 : sosdet.game.GameStationedDivs.get().divs().owner(div);
    }

    /** Whether the player of stationed division {@code div} gives the host command of it, as the world holds it now. */
    private static boolean stationGranted(int div) {
        sosdet.game.station.StationedDivs d = sosdet.game.GameStationedDivs.get().divs();
        return sosdet.game.GameStations.get().granted(d.army(div), d.iteration(div));
    }

    /**
     * The UI, outside the step (SOS-234): whether this PC's player may select division {@code div} of the city on screen
     * as far as stationed allies go: a stationed ally's division by its player, who views the city, and by the host
     * while that player gives them command (owner, 2026-11-19); every other division as before.
     */
    public static boolean stationSelectable(int div) {
        Session s = Engine.session();
        if (s == null || !s.ownCity || s.battle != null || s.localRuns()) {
            return true;
        }
        int owner = stationOwner(s, div);
        return owner < 0 || sosdet.game.station.StationOrders.selectable(s.localHuman, owner, s.viewing() != null,
                stationGranted(div));
    }

    /**
     * Patch 95, the division cards (owner, 2026-11-19): the banner of the player division {@code d} belongs to, drawn in
     * the card's top right corner, when that player isn't this PC's; null for this PC's own divisions, an NPC's, and
     * without a session. The zoomed-out map, the battle panel and the conscripts window draw it. UI thread, outside the
     * step, never hashed. No allocation.
     */
    public static snake2d.util.sprite.SPRITE divBanner(game.battle.div.Div d) {
        Session s = Engine.session();
        if (s == null || d == null || s.loading) {
            return null;
        }
        int owner = divHuman(s, d);
        if (owner < 0 || owner == s.localHuman) {
            return null;
        }
        Faction f = FACTIONS.getByIndex(owner);
        return f instanceof Player ? f.banner().MEDIUM : null;
    }

    /**
     * The human division {@code d} belongs to, or -1 for an NPC's: in a battle by its roster; in the city on screen a
     * stationed ally's by the registry, the city's own by the city's player (in a view, its owner: SOS-82).
     */
    private static int divHuman(Session s, game.battle.div.Div d) {
        BattleRoster r = s.roster();
        if (r != null && r.owners != null) {
            return d.index() < r.owners.length ? r.owners[d.index()] : -1;
        }
        if (d.army() != GAME.ARMIES().player()) {
            return -1;
        }
        int stationed = s.ownCity ? stationOwner(s, d.index()) : -1;
        return stationed >= 0 ? stationed : FACTIONS.player().index();
    }

    /**
     * {@code AiHooks.muster} and the selection panel's Muster button (owner, 2026-11-19): a stationed ally's division
     * stays mustered in the host's city, so nobody demusters it.
     */
    public static boolean musterLocked(game.battle.div.Div div) {
        return stationedDiv(div);
    }

    /** Patch 95, the selection panel's Muster button (owner, 2026-11-19): greyed while every division selected stays mustered. */
    public static boolean musterLocked(snake2d.util.sets.LIST<game.battle.div.Div> selected) {
        if (selected.size() == 0) {
            return false;
        }
        for (int i = 0; i < selected.size(); i++) {
            if (!stationedDiv(selected.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Patch 99-capital-walls, {@code RDBuildings.levelWall} (owner, 2026-11-19, batch 13 item 16): the world map draws
     * a human's capital with the walls its city last reported, on every PC alike, its own human's included; -1 for any
     * other region, or before the human's first report, where vanilla's value stays. Drawing only.
     */
    public static double capitalWalls(world.map.regions.Region reg) {
        Session s = Engine.session();
        if (s == null || reg == null) {
            return -1;
        }
        for (int h : s.humans()) {
            game.faction.Faction f = FACTIONS.getByIndex(h);
            if (f != null && f.capitolRegion() == reg) {
                sosdet.report.CityReport r = s.reports(h).current();
                return r == null ? -1 : r.get(sosdet.report.Field.CAPITAL_WALLS, 0);
            }
        }
        return -1;
    }

    /** The battle panel's Restart prompt in a session (owner, 2026-11-19): the press calls the players' vote. */
    private static final String RESTART_ASK = "Ask the players to restart the battle? Majority decides.";

    /**
     * Patch 95, the battle panel's Restart (SOS-231, owner 2026-11-19): in a session it asks whether to call the players'
     * vote, with Ok and Cancel; Ok runs {@code yes}, the restart, which calls the vote. True when it asked.
     */
    public static boolean restartPrompt(snake2d.util.misc.ACTION yes) {
        if (Engine.session() == null) {
            return false;
        }
        view.main.VIEW.inters().yesNo.activate(RESTART_ASK, yes, snake2d.util.misc.ACTION.NOP, true);
        return true;
    }

    /**
     * {@code StatsPopulation}'s count, as a person is added or removed (owner, 2026-11-19, 10b point A): a stationed
     * ally's soldier isn't counted in the host's population. The count runs again whenever the person's division changes
     * and at every load, so it stays balanced: the registry of stationed divisions loads ahead of the city's people.
     * Per person added or removed: no allocation.
     */
    public static boolean uncountedPerson(settlement.stats.Induvidual i) {
        if (Engine.session() == null) {
            return false;
        }
        game.battle.div.Div d = i.division();
        // the registry only, never the battle's state: it is the same all through one loaded game, so every add
        // and remove agrees
        return d != null && d.army() == game.GAME.ARMIES().player()
                && sosdet.game.GameHumans.get().stationedDivs().divs().stationed(d.index());
    }

    /** The UI (SOS-234): whether division {@code div} of the city on screen holds a stationed ally's soldiers. */
    public static boolean stationedOnScreen(int div) {
        Session s = Engine.session();
        return s != null && s.ownCity && s.battle == null && !s.localRuns() && stationOwner(s, div) >= 0;
    }

    /**
     * Outside the step (SOS-234): whether this PC's order for division {@code div} is a stationed ally's for its own
     * soldiers in the host's city it views, which goes to the log although the view only watches otherwise.
     */
    private static boolean stationOrder(Session s, int kind, int div) {
        return kind < sosdet.ai.AiEntry.SPEED && div >= 0 && s.ownCity && s.viewing() != null && s.battle == null
                && !s.localRuns() && s.plans().inGame() && sosdet.game.GameStationedDivs.get().divs().owner(div) == s.localHuman;
    }

    /**
     * A world command (SOS-233): the host's city tail fills a stationed army's supplies from its stockpiles, and its next
     * report gives them to the army (B2), as {@link #armySupplies(WArmy, int)}; true when queued.
     */
    public static boolean stationSupply(WArmy a) {
        Txn x = toCity(TxnKind.STATION_SUPPLY);
        if (x == null) {
            return false;
        }
        x.a = a;
        return true;
    }

    /**
     * In the world part (owner, 2026-11-19): a stationed army's divisions {@code f} reach the city of the human in
     * {@code host}: they come in, or their soldiers there take their men, equipment and training again
     * ({@code TxnKind.STATION_DIVS}).
     */
    public static void stationDivs(int host, sosdet.game.GameStations.Fighters f) {
        Txn x = toCity(TxnKind.STATION_DIVS, host);
        if (x != null) {
            x.b = f;
        }
    }

    /**
     * In the world part (owner, 2026-11-19, stationing's third version): the division of {@code key} of the army at
     * {@code army} with {@code iteration} leaves the city of the human in {@code host} for the camp
     * ({@code TxnKind.STATION_CAMP}).
     */
    public static void stationCamp(int host, int army, int iteration, int key) {
        Txn x = toCity(TxnKind.STATION_CAMP, host);
        if (x != null) {
            x.i = army;
            x.j = iteration;
            x.d = key;
        }
    }

    /**
     * Patches 15-humans ({@code PFieldBattle}, {@code PRegAttack}) and 99-world-battles ({@code Defender}), in the world
     * part, the same on every PC (owner, 2026-11-19): a stationed army is never a battle's target nor starts one; it
     * still helps in one nearby ({@code Util.fill}). No allocation.
     */
    public static boolean stationedArmy(WArmy a) {
        Session s = Engine.session();
        return s != null && a != null && sosdet.game.GameStations.get().stationed(a);
    }

    /**
     * Patch 96-cmd-world and the mod's move tool (owner, 2026-11-19): why the player can't attack {@code a} directly,
     * or null.
     */
    public static String stationedAttackRefusal(WArmy a) {
        if (!stationedArmy(a)) {
            return null;
        }
        int i = sosdet.game.GameStations.get().book().find(a.armyIndex(), a.iteration());
        return "Stationed at " + FACTIONS.getByIndex(sosdet.game.GameStations.get().book().host(i)).name
                + "'s capital: it can't be attacked.";
    }

    /** The mod's move tool and the move commands (owner, 2026-11-19): why {@code a} can't move now, or null. */
    public static String stationMoveRefusal(WArmy a) {
        return Engine.session() == null || a == null ? null : sosdet.game.GameStations.get().moveRefusal(a);
    }

    /** Patch 96-cmd-world (owner, 2026-11-19): why world division {@code d} can't be recalled or reassigned, or null. */
    public static String stationRecallRefusal(world.army.ADDiv d) {
        return Engine.session() == null ? null : sosdet.game.GameStations.get().recallRefusal(d);
    }

    /** Patch 96-cmd-world, the conscripts window's Recall (owner, 2026-11-19): as above, for city division {@code div}. */
    public static String stationRecallRefusal(game.battle.div.Div div) {
        if (Engine.session() == null || div == null) {
            return null;
        }
        world.army.WDIV w = world.army.AD.cityDivs().get(div);
        return w instanceof world.army.ADDiv ? stationRecallRefusal((world.army.ADDiv) w) : null;
    }

    /** Patch 96-cmd-world, the army window (owner, 2026-11-19): world division {@code d} is in a host's city. */
    public static boolean stationedInCity(world.army.ADDiv d) {
        return Engine.session() != null && sosdet.game.GameStations.get().inCity(d);
    }

    /** The division popup's Leave for the camp (owner, 2026-11-19): its hover. */
    public static final String CAMP_TITLE = "Leave for the camp";
    public static final String CAMP_TEXT = "This stationed division leaves the city by the entry point and waits in its "
            + "army's camp beside the city. The army can move once every division is in the camp. Use Station again to "
            + "bring them back in.";

    /**
     * Patch 95-player-orders, the division popup's Leave for the camp (owner, 2026-11-19), between steps: for the one
     * selected division {@code div} of army 0, null when it isn't a stationed division this PC's player commands (the
     * button hides), "" when it may leave now, or why not.
     */
    public static String campState(game.battle.div.Div div) {
        Session s = Engine.session();
        if (s == null || div == null || s.localRuns() || s.battle != null) {
            return null;
        }
        sosdet.game.GameStationedDivs c = sosdet.game.GameStationedDivs.get();
        int d = div.index();
        if (div.army() != GAME.ARMIES().player() || !c.divs().stationed(d)) {
            return null;
        }
        WArmy a = sosdet.game.cmd.Args.army(c.divs().army(d), c.divs().iteration(d));
        if (a == null || !sosdet.game.GameStations.get().commandsCamp(a)) {
            return null;
        }
        String why = sosdet.game.GameStations.get().campRefusal(a, c.divs().key(d));
        if (why != null) {
            return why;
        }
        return c.nearEntry(d) ? "" : "Bring a soldier of this division within " + sosdet.game.GameStationedDivs.CAMP_TILES
                + " tiles of an entry point of the city.";
    }

    /** The division popup's Leave for the camp pressed for army 0's division {@code div}: a command, applied at its step. */
    public static void campPressed(game.battle.div.Div div) {
        if (!"".equals(campState(div))) {
            return;
        }
        sosdet.game.GameStationedDivs c = sosdet.game.GameStationedDivs.get();
        WArmy a = sosdet.game.cmd.Args.army(c.divs().army(div.index()), c.divs().iteration(div.index()));
        sosdet.game.cmd.Stations.camp(a, c.divs().key(div.index()));
    }

    /**
     * In the world part (owner, 2026-11-19): the stationing of the army at {@code army} with {@code iteration} ended: its
     * soldiers leave the city of the human in {@code host} ({@code TxnKind.STATION_LEAVE}).
     */
    public static void stationLeave(int host, int army, int iteration) {
        Txn x = toCity(TxnKind.STATION_LEAVE, host);
        if (x != null) {
            x.i = army;
            x.j = iteration;
        }
    }

    /** As {@link #armySupplies(WArmy, int)}, for {@code men} recruited of a race (the recruit command). */
    public static boolean armySupplies(WArmy a, Object race, int men) {
        Txn x = toCity(TxnKind.ARMY_SUPPLY_RECRUIT);
        if (x == null) {
            return false;
        }
        x.a = a;
        x.b = race;
        x.i = men;
        return true;
    }

    /**
     * {@code WDivCity.resolve} (C5): a world battle's result for a capitol garrison division of the human in
     * {@code human}, whose city fought (SOS-46); true when queued.
     */
    public static boolean garrisonResolve(Object div, int survivors, double experiencePerMan, int human) {
        Txn x = toCity(TxnKind.GARRISON_RESOLVE);
        if (x == null) {
            return false;
        }
        x.human = human;
        x.a = div;
        x.i = survivors;
        x.d = experiencePerMan;
        return true;
    }

    /** {@code WDivCity.resolve(Induvidual[])} (C5): true when queued, for the capitol's human (SOS-46). */
    public static boolean garrisonResolve(Object div, Induvidual[] survivors, int human) {
        Txn x = toCity(TxnKind.GARRISON_RESOLVE_PEOPLE);
        if (x == null) {
            return false;
        }
        x.human = human;
        x.a = div;
        x.b = survivors;
        return true;
    }

    /**
     * {@code Invador.invade} (C6): in the world part the world gives the invasion its ref, the report's next one plus the
     * world's own invasions since, so every PC knows it at once and the city tail starts the invasion with it.
     */
    public static int invasionRef() {
        return (int) Engine.session().reports().value(Field.INVASION_REF, 0);
    }

    /** C14 (SOS-46): the span of one city's invasion refs in the world's; slot 0's refs stay as they are (old saves). */
    private static final int INVASION_REF_SPAN = 1 << 24;

    /**
     * The world's name for a city's invasion ref (C14, SOS-46): in the world part, of the current human's city; elsewhere
     * (and without a session) the city's own ref, as in vanilla.
     */
    public static int worldInvasionRef(int cityRef) {
        Session s = Engine.session();
        int h = s == null || s.part != StepParts.WORLD_PART ? 0 : s.currentHuman;
        return h * INVASION_REF_SPAN + cityRef;
    }

    /**
     * {@code Invador.invade} (C6): true when queued for the city tail. The world part reads the city invaded from here on
     * (SOS-143): a raid checks it at its next update, before the city's next report, and left at once when it read the
     * last report's "not invading". {@code army} is the world army that invades, null for a raider's.
     */
    public static boolean invade(Object spec, Object army) {
        Txn x = toCity(TxnKind.INVADE);
        if (x == null) {
            return false;
        }
        x.a = spec;
        Session s = Engine.session();
        Reports r = s.reports(x.human);
        r.change(s.clock.step(), Field.INVASION_REF, 0, 1);
        r.change(s.clock.step(), Field.INVADING, 0, 1);
        int fi = ((settlement.battle.invasion.InvasionSpec) spec).fi;
        if (s.invasionNotices.size() < Session.NOTICES_MAX) { // every PC learns it at this step: the mod tells every player (SOS-92 F)
            s.invasionNotices.add(new long[] {s.clock.step(), x.human, fi >= 0 ? fi : army == null ? Engine.RAIDERS : -1});
        }
        return true;
    }


    /** {@code Invador.invade} in the city tail: true while it starts the invasion the world part made. */
    public static boolean invasionArrives(Object spec) {
        Session s = Engine.session();
        if (s == null) {
            return false;
        }
        Txn t = s.txns.applying();
        return t != null && t.kind == TxnKind.INVADE && t.a == spec;
    }

    /** {@code Invador.cancel} (C6): true when queued. */
    public static boolean invasionCancel(int ref) {
        Session s = Engine.session();
        if (s != null && s.worldLoading) {
            return true; // a world resync clears the raiders it reloads; the city's invasion goes on
        }
        Txn x = toCity(TxnKind.INVASION_CANCEL);
        if (x == null) {
            return false;
        }
        x.human = ref / INVASION_REF_SPAN; // the city whose invasion it is: the world names it by its human (C14, SOS-46)
        x.i = ref % INVASION_REF_SPAN;
        return true;
    }

    /**
     * {@code Invador}'s diplomacy listener (C6): a war with the player ended in the world part; the city tail runs the
     * listener, which calls off that faction's invasions. True when queued.
     */
    public static boolean warEnded(Object listener, Object faction, Object other, Object old, Object stance) {
        Session s = Engine.session();
        if (s == null || s.part != StepParts.WORLD_PART) {
            return false;
        }
        boolean fh = faction instanceof Player;
        boolean oh = other instanceof Player;
        if (fh == oh && (fh || s.humans().length > 1)) {
            // no human's city holds invasions of it: a war between humans, or (with several humans) between NPCs; with
            // one human a war between NPCs still goes to its city, as in vanilla (C13, SOS-46)
            return true;
        }
        Txn x = toCity(TxnKind.WAR_ENDED);
        if (fh != oh) {
            x.human = ((Faction) (fh ? faction : other)).index(); // the human side's city calls off the other's invasions
        }
        x.a = listener;
        x.b = new Object[] {faction, other, old, stance};
        return true;
    }

    /**
     * {@code Immigration.setHigher} (A2, SOS-46): in the world part, a transaction for the current human's city, whose
     * haven it is; true when queued.
     */
    public static boolean immigrantsHigher(Object race, int am) {
        Txn x = toCity(TxnKind.IMMIGRANTS_HIGHER);
        if (x == null) {
            return false;
        }
        x.a = race;
        x.i = am;
        return true;
    }

    // ------------------------------------------------------------ city inputs to the world (ADR 0005 §2)

    /** In the city part, an input for the next report; outside it, null. */
    private static Session inCityPart() {
        Session s = Engine.session();
        return s != null && s.part == StepParts.CITY ? s : null;
    }

    /**
     * {@code WDivStoredAll.add} (B1): in the city part, the soldier joins their world division when the city's next
     * report applies; true when sent.
     */
    public static boolean soldierJoins(Induvidual i, int div) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().soldierJoins(i, div));
        return true;
    }

    /** {@code ADSupply.current().set} (B2): in the city part, the change goes to the world in the next report. */
    public static boolean supplyFromCity(int supply, WArmy a, int delta) {
        Session s = inCityPart();
        if (s == null || a == null) {
            return false;
        }
        if (delta != 0) {
            s.cityInputs.add(s.inputs().supply(supply, a, delta));
        }
        return true;
    }

    /** The outcomes {@code Invador.tell} passes to the invasion listeners (B4). */
    public static final int TELL_VICTORY = 0;
    public static final int TELL_DEFEAT = 1;
    public static final int TELL_WEIRDNESS = 2;

    /** {@code Invador.tell} (B4): in the city part, an invasion's outcome reaches the world's listeners in the next report. */
    public static boolean invasionTell(int kind, int lossed, int kills, int ref) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().invasionTell(kind, lossed, kills, ref));
        return true;
    }

    /** {@code ADStats.report} (B4): in the city part, the battle reaches the army stats in the next report. */
    public static boolean battleStats(Faction f, boolean victory, int losses, int kills) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().battleStats(f, victory, losses, kills));
        return true;
    }

    /** {@code Invasion.loose} (B4): in the city part, the invader takes the player as vassal in the world part. */
    public static boolean vassal(Faction f) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().vassal(f));
        return true;
    }

    /**
     * {@code Attack.afterExit} (B4): in the city part, the survivors of a world division that fought the invaders in the
     * city reach it in the next report.
     */
    public static boolean divResolve(Object div, Induvidual[] survivors) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().divResolve(div, survivors));
        return true;
    }

    /** {@code Attack.afterExit} after a sally (SOS-145): as above, for a local battle's survivor count and their mean experience. */
    public static boolean divResolve(Object div, int survivors, double experience) {
        Session s = inCityPart();
        if (s == null) {
            return false;
        }
        s.cityInputs.add(s.inputs().divResolve(div, survivors, experience));
        return true;
    }

    /** The targets and kinds of world mark a scripted event sets ({@code EContext}'s selections, B6). */
    public static final int EVENT_REGION = 0;
    public static final int EVENT_FACTION = 1;
    public static final int EVENT_ROYAL = 2;
    public static final int EVENT_FLAG = 0;
    public static final int EVENT_MARK = 1;

    /**
     * {@code EContext}'s selections (B6): outside the world part a scripted event's world mark travels in the city's
     * next report instead of changing the world; {@code world} is the world's value now. True when handled so.
     */
    public static boolean eventMarkSet(int target, int kind, int index, int value, int world) {
        Session s = Engine.session();
        if (s == null || s.part == StepParts.WORLD_PART) {
            return false;
        }
        if (s.eventMarks.set(target, kind, index, value, world)) {
            s.cityInputs.add(s.inputs().eventMark(target, kind, index, value));
        }
        return true;
    }

    /** {@code EContext}'s selections (B6): outside the world part, the world's mark with what the city sent over it. */
    public static int eventMarkGet(int target, int kind, int index, int world) {
        Session s = Engine.session();
        if (s == null || s.part == StepParts.WORLD_PART) {
            return world;
        }
        return s.eventMarks.read(target, kind, index, world);
    }

    /**
     * A scripted event's world action ({@code _BOOST_PERM}, {@code _OPINION}, {@code _REGION_POP}, {@code _INVASION}
     * and their removals, B6): outside the world part it travels in the city's next report, and the world part runs
     * it. True when sent.
     */
    public static boolean eventAction(Object action, Object event, Object context) {
        Session s = Engine.session();
        if (s == null || s.part == StepParts.WORLD_PART) {
            return false;
        }
        s.cityInputs.add(s.inputs().eventAction(action, event, context));
        return true;
    }

    /**
     * A city rolled event {@code key} (SOS-125): a global event travels in the city's report and starts when the world
     * part has ordered it, so no city starts one alone. True when it travels.
     */
    public static boolean globalEventRolled(Object event, String key) {
        Session s = Engine.session();
        if (s == null || !GlobalEvents.global(key)) {
            return false;
        }
        s.cityInputs.add(s.inputs().globalEvent(event, FACTIONS.player().index()));
        return true;
    }

    /** How many global events are under way: each city's event handler reads them every step. */
    public static int globalEvents() {
        Session s = Engine.session();
        return s == null ? 0 : s.globalEvents.size();
    }

    public static int globalEvent(int i) {
        return Engine.session().globalEvents.get(i).event;
    }

    /** The event's other variant, or the event itself. */
    public static int globalEventTwin(int i) {
        return Engine.session().globalEvents.get(i).twin;
    }

    public static double globalEventSecond(int i) {
        return Engine.session().globalEvents.get(i).second;
    }

    /** Whether this city runs event {@code i}, not only reads its message: a world news event runs on one city. */
    public static boolean globalEventRuns(int i, String key) {
        return !GlobalEvents.news(key) || Engine.session().globalEvents.get(i).origin == FACTIONS.player().index();
    }

    /** The list a save reads and writes; a game with no session has none. */
    public static GlobalEvents globalEventList() {
        Session s = Engine.session();
        return s == null ? new GlobalEvents() : s.globalEvents;
    }

    /**
     * {@code SETT.CreateFromWorldMap} starts (hook 18): in a session, a city's generation (a PC's own city at setup, the
     * landing view's Regenerate) keeps the world's state. It re-rolls the NPCs' production boosts on this PC only
     * ({@code Recipes.clear}); they are put back at {@link #cityGenerateEnd}. A battle's generation runs as vanilla
     * (SOS-56).
     */
    public static void cityGenerateBegin(boolean isBattle) {
        Session s = Engine.session();
        if (s == null || isBattle) {
            return;
        }
        s.keptBoosts = GameOwnCity.boosts();
    }

    /** {@code SETT.CreateFromWorldMap} ends (hook 18). */
    public static void cityGenerateEnd() {
        Session s = Engine.session();
        if (s == null || s.keptBoosts == null) {
            return;
        }
        GameOwnCity.restore(s.keptBoosts);
        s.keptBoosts = null;
    }

    /** A cache kept per update ({@code GAME.updateI()}) that must not carry the city part's values into the world part. */
    public static int partKey(int updateI) {
        return reportRead() ? ~updateI : updateI;
    }

    /**
     * True with a session anywhere but the world part's own thread (the city part, the UI between steps, another
     * thread): a world cache whose value comes from the city, such as an army's power, is computed afresh there and
     * neither read nor filled, so the world part only ever sees the value it made from the report (ADR 0005).
     */
    public static boolean worldCacheClosed() {
        Session s = Engine.session();
        return s != null && (s.part != StepParts.WORLD_PART || !s.streams.isSimulationThread());
    }

    /** {@code ADSupply.current().get}: outside the world part, what the city sent the army that the world has not applied. */
    public static int supplyPending(int supply, WArmy a) {
        Session s = Engine.session();
        return s == null || a == null || s.part == StepParts.WORLD_PART ? 0
                : s.sentSupplies.pending(supply, a.armyIndex(), a.iteration());
    }

    // ------------------------------------------------------------ the logs' rings (SOS-249)

    /**
     * Inside the step, while the log's {@code stepBegin} applies an entry: its number in the applied ring; -1 for an
     * entry from a local battle's tape, which the ring doesn't hold.
     */
    public static long appliedNow() {
        return Engine.session().ai().applyingSeq();
    }

    /** Inside the step: the entry numbered {@code seq} in the applied ring was skipped on every PC that applied it; -1: none. */
    public static void appliedSkipped(long seq) {
        Engine.session().ai().appliedLog().skip(seq);
    }

    /**
     * Patch {@code 96-cmd-world}: an army's order or its creation, recorded for the logs ({@code ArmyOrders}) in the
     * step's world part only, where every PC gives the same orders; elsewhere (a load, a carve, the UI) nothing. A stop
     * of an army that stands, or a disband of one not on the map, is no order. Records only: no draw, no write,
     * nothing the hash reads, no allocation.
     */
    public static void armyOrder(WArmy a, ArmyOrder.Kind kind, int tx, int ty, int target) {
        Session s = Engine.session();
        if (s == null || s.part != StepParts.WORLD_PART || !s.streams.isSimulationThread()) {
            return;
        }
        if (kind == ArmyOrder.Kind.STOP && (a.state() == WArmyState.fortifying || a.state() == WArmyState.fortified)) {
            return;
        }
        if (kind == ArmyOrder.Kind.DISBAND && !a.added()) {
            return;
        }
        Faction f = a.faction();
        s.armyOrders.record(s.clock.step(), a.armyIndex(), f == null ? -1 : f.index(), kind, tx, ty, target);
    }

    // ------------------------------------------------------------ RND: the two streams (B10)

    /** The stream for this draw: the game's own generator (simulation) or a cosmetic one. */
    public static Random random(Random simulation) {
        Session s = Engine.session();
        return s == null ? simulation : s.streams.pick(simulation);
    }

    /** Visual-only code inside the step (tree sway, light flicker) draws cosmetic until {@link #cosmeticEnd()}. */
    public static void cosmeticBegin() {
        Session s = Engine.session();
        if (s != null) {
            s.streams.cosmeticBegin();
        }
    }

    public static void cosmeticEnd() {
        Session s = Engine.session();
        if (s != null) {
            s.streams.cosmeticEnd();
        }
    }

    // ------------------------------------------------------------ battle threads and paths (B8, B9)

    /** True when the battle jobs run now, inside this step, instead of on their own threads. */
    public static boolean battleJobsNow(double ds) {
        Session s = Engine.session();
        return s != null && ds > 0 && s.streams.inStep();
    }

    public static void runBattleJobs(Runnable orders, Runnable centres, Runnable trajectories, Runnable general,
            Runnable status) {
        Session s = Engine.session();
        boolean local = s.localRuns();
        if (local != s.jobs.local && s.ai().mode() != AiMode.IN_STEP) {
            // the general's thread starts again as the battle's: on its fighter's PC it runs the local battle's
            // general, its changes on the tape; a watcher's runs none (SOS-150). On the host it stops its city's own
            // general first, an assault's, as both used one flooder (SOS-145). At the end it stops the battle's general
            // before its captures can reach the city, then starts as before.
            GAME.BATTLE_THREADS().pause();
            if (!local) {
                s.localGeneral.end();
            }
            GAME.BATTLE_THREADS().unpause(false);
        }
        s.jobs.local = local;
        s.jobs.run(s.clock.step(), orders, centres, trajectories, general, status, s.ai().mode() == AiMode.IN_STEP);
    }

    /**
     * True when a battle thread's own thread must not start: with a session its job runs inside the step. The one
     * exception is the AI general on the host, which runs on its own thread as in vanilla.
     */
    public static boolean threadRunsInStep(boolean general) {
        Session s = Engine.session();
        return s != null && !(general && (s.ai().mode() == AiMode.HOST && !s.localRuns() || localGeneralHere(s)));
    }

    /** True on a local battle's fighter's PC: the battle's general runs on its own thread (SOS-150). */
    private static boolean localGeneralHere(Session s) {
        return s.localHere() != null && s.ai().mode() != AiMode.IN_STEP;
    }

    /** What a battle thread's {@code working()} answers; {@code vanilla} is its own answer. */
    public static boolean slaveWorking(boolean vanilla) {
        Session s = Engine.session();
        if (s == null || s.ai().capturing() || s.localGeneral.is(Thread.currentThread())) {
            return vanilla; // the host's general runs its own thread, as in vanilla, and a local battle's (SOS-150)
        }
        return s.jobs.running();
    }

    // ------------------------------------------------------------ the AI general on the host (B15)

    /** The general's job starts; on the host this is its own thread, whose changes are captured from now on. */
    public static void aiGeneralJob() {
        Session s = Engine.session();
        if (s != null && localGeneralHere(s)) {
            s.localGeneral.threadIs(Thread.currentThread()); // its changes go on the battle's tape (SOS-150)
        } else if (s != null && !s.localRuns()) {
            s.ai().generalThreadIs(Thread.currentThread());
        }
    }

    /** True on the host's general thread: a change goes into the AI log instead of the live state. */
    public static boolean aiCapturing() {
        Session s = Engine.session();
        return s != null && (s.ai().capturing() || s.localGeneral.is(Thread.currentThread()));
    }

    /** A change from the host's general thread, applied by every PC at step N + 30. */
    public static void aiCapture(int kind, int div, byte[] payload) {
        Session s = Engine.session();
        if (s.localGeneral.is(Thread.currentThread())) {
            if (s.localHere() != null) { // past the battle's end its general's last changes are dropped (SOS-150)
                s.localGeneral.capture(kind, div, payload);
            }
            return;
        }
        s.ai().capture(kind, div, payload);
    }

    /**
     * True when a player's order is captured into the log instead of applied: with a log, outside the step, and not
     * on the general's thread (B16).
     */
    public static boolean ordersCapturing() {
        Session s = Engine.session();
        // a local battle's too: they apply at the next step, on the tape a watcher runs from (SOS-109)
        return s != null && !s.streams.inStep() && !s.loading && !s.editingWorld && s.ai().capturingOrders();
    }

    /** A player's order on this PC: into the host's log, through it on a peer. */
    public static void orderCapture(int kind, int div, byte[] payload) {
        Session s = Engine.session();
        LocalBattle b = s.localHere();
        boolean world = kind == sosdet.ai.AiEntry.COMMAND && sosdet.game.cmd.CommandParts.world(payload);
        if (b != null && !world) {
            s.tape.add(kind, div, b.pc, payload); // the world's commands go through the log, as every PC's
            return;
        }
        if (!world && s.allyHere() != null) { // through the log to the battle's PC, which puts it on the tape (SOS-119)
            s.ai().captureOrder(sosdet.ai.AiEntry.COMMAND, -1, sosdet.game.cmd.MapBattles.localOrderCommand(kind, div, payload));
            return;
        }
        s.ai().captureOrder(kind, div, payload, stationOrder(s, kind, div));
    }

    /** Who commands each battle division (SOS-15); null without a session, and then nothing is restricted. */
    public static Commanders commanders() {
        Session s = Engine.session();
        return s == null ? null : s.ai().commanders();
    }

    /** The session's game adapter for the AI (host or peer mode), which also encodes the general's orders. */
    public static AiApplier aiApplier() {
        return Engine.session().ai().applier();
    }

    /** The path finder keeps one scratch per share; job i of a step always runs on share i % PATH_SHARES. */
    public static final int PATH_SHARES = PathWorkers.SHARES;

    /** True with a session: a path is never handed to the game's own path thread, which answers at no fixed step. */
    public static boolean pathsNow() {
        return Engine.session() != null;
    }

    /**
     * Patch 42, the entity loop: true on the simulation thread of a session, where the loop leaves its collision scans
     * and its presence reports to the grid's phase after it (SyxSpeed stage 6b, engine ADR 0005).
     */
    public static boolean gridPhase() {
        Session s = Engine.session();
        return s != null && s.streams.isSimulationThread();
    }

    /** Patch 42: runs a read-only phase of the step on the step workers and returns once every share is done. */
    public static void stepPhase(StepShares p, int items) {
        Engine.session().team.run(p, items);
    }

    /** Patch 42: the number of shares {@link #stepPhase} splits a phase into; the same for the whole session. */
    public static int stepShares() {
        return Engine.session().team.size();
    }

    /**
     * True in the step on the simulation thread: the job waits in {@code q} for the step's end, where the path threads
     * run it before the hash (SOS-37). Outside the step the caller computes the path at once.
     */
    public static boolean queuePath(PathQueue q) {
        Session s = Engine.session();
        if (s == null || !s.streams.isSimulationThread()) {
            return false;
        }
        if (s.pathQueue != null && s.pathQueue != q) {
            throw new IllegalStateException("SOSDET: a second path queue in step " + s.clock.step());
        }
        s.pathQueue = q;
        return true;
    }

    /** A path computed at once, outside the step. */
    public static void pathDone(long nanos) {
        Session s = Engine.session();
        if (s != null) {
            s.pathJobs++;
            s.pathNanos += nanos;
        }
    }

    // ------------------------------------------------------------ loading and graphics-thread jobs (SOS-23)

    /** A save starts loading on this thread. Every load restarts the session at step 0, a resync load at its step. */
    public static void loadBegin() {
        Session s = Engine.session();
        if (s == null) {
            return;
        }
        s.plans().discard();
        s.worldPrompt = null; // a load builds a new view: no prompt is open
        s.worldPromptClose = null;
        s.worldPromptTimeout = null;
        s.worldPromptArmies = Session.NO_ARMIES;
        s.worldPromptOther = -1;
        s.worldPromptOtherNext = -1;
        s.worldPromptSally = -1;
        s.worldPromptSallyNext = -1;
        s.allies = Session.NO_ARMIES;
        s.allyAnswers = Session.NO_ARMIES;
        s.alliesNext = Session.NO_ARMIES;
        s.worldPromptReady = 0;
        s.pvpEngageAt = -1;
        s.promptTimer.close();
        s.stepPrompts.clear(); // the load's questions are not asked again
        s.stepPromptShown = -1;
        s.bannerDraft.reset(); // the load's banners are every PC's: no draft or Accept of this PC's is over them (SOS-78)
        if (s.plans().inGame()) { // unit tests have no game to reset
            WorldStatics.reset();
            s.dropGameObjects();
        }
        s.afterLoad();
        s.loading = true;
        if (s.loadSeed != 0) {
            // Draws made while loading (prisoners' crimes) belong to the simulation, seeded the same everywhere.
            RND.setSeed(s.loadSeed);
            s.streams.enter();
        }
    }

    public static void loadEnd() {
        Session s = Engine.session();
        if (s == null) {
            return;
        }
        s.loading = false;
        if (s.plans().inGame()) {
            s.dropGameObjects(); // anything made while loading saw a game half built (SOS-46)
            if (s.ownCity && s.clock.step() > 0) {
                s.checkPcHumans(); // a load in the run (a resync, a battle's end): its humans must still match the PCs
            }
        }
        if (s.loadSeed != 0) {
            s.streams.leave();
        }
        if (s.resyncDraws >= 0) {
            s.streams.drawsSinceLoad(s.resyncDraws);
            s.resyncDraws = -1;
            if (s.viewLoading) {
                s.viewLoadEnd(); // the world's move remainders back, the view's hashes from here (SOS-82)
            }
            if (s.viewBackLoading) {
                s.viewBackWorld(); // the viewer's own city is back: the world it ran goes into it (SOS-82)
            }
            if (s.localBackLoading) {
                s.localBackWorld(); // a local battle's PC: its city is back, the world it ran goes in (SOS-93)
                GAME.SPEED.speedSet(s.seenSpeed); // the save's speed isn't the player's: no change to send
            }
            if (s.localRestartLoading) {
                s.localRestartWorld(); // a local battle's restart: the battle as generated, the world it ran goes in (SOS-231)
            }
            if (s.plans().inGame()) {
                // a map battle's end or a resync: the session goes on at this step, with no "click to continue" (SOS-41)
                VIEW.inters().load.deactivate();
            }
        }
        if (s.plans().inGame()) {
            sosdet.game.GameWorldSetup.repairCapitalInfo(); // a campaign from before SOS-185: every PC, the same save
            sosdet.game.GameEdicts.repairCapitals(); // a human's capital with its NPC's edicts (plan 0025): every PC, the same save
            // The world minimap's repaint that a load asks for, on the load screen instead of in the first step (about
            // 300 ms in a fresh process, every PC waiting on it; SyxSpeed plan, stage 5). It only draws.
            world.WORLD.MINIMAP().update();
        }
        for (Runnable r : s.afterLoads) {
            r.run(); // the new game is set: the mod puts its per-update actions and windows in it again (plan 0006)
        }
    }

    /**
     * A slave recipe's NPC production boost ({@code Creator.all}), which vanilla draws as the game is built and no save
     * holds. A process's first game makes draws a later one doesn't, so a PC just started and one that had played held
     * different boosts from one save, and couldn't resume it together (playtest of 2026-11-01). With a load seed it
     * comes from that seed, the same on every PC at every load, in {@code FBoost.randomize}'s range.
     */
    public static double unsavedBoost(int recipe, double drawn) {
        Session s = Engine.session();
        if (s == null || s.loadSeed == 0) {
            return drawn;
        }
        long h = HashLog.mix(HashLog.mix(HashLog.start(), s.loadSeed), recipe);
        return 0.65 + 0.35 * ((h >>> 11) * 0x1.0p-53);
    }

    /**
     * True with a session: a number box ({@code GInputInt}) keeps what was typed while it has the keyboard. The value
     * applies 30 steps later, so showing the current value turned a typed "12" into "02".
     */
    public static boolean keepTypedNumber() {
        return Engine.session() != null;
    }

    /**
     * Around the game's own save (menu, quick and auto saves) in a session: this PC's room plan stays out of it. A
     * second session on the same game registers again; both calls then find the plan already handled.
     */
    private static void gameSave(boolean before) {
        Session s = Engine.session();
        if (s == null) {
            return;
        }
        if (before) {
            s.plans().beforeGameSave();
        } else {
            s.plans().afterGameSave();
        }
    }

    /** Whether a job handed to the graphics thread now comes from the simulation (so its draws are simulation draws). */
    public static boolean simulationThreadNow() {
        Session s = Engine.session();
        return s != null && s.streams.isSimulationThread();
    }

    /** The graphics thread runs a job the waiting simulation thread handed over; returns what {@link #glJobEnd} needs. */
    public static Thread glJobBegin(boolean fromSimulation) {
        Session s = Engine.session();
        return s != null && fromSimulation ? s.streams.lend() : null;
    }

    public static void glJobEnd(boolean fromSimulation, Thread previous) {
        Session s = Engine.session();
        if (s != null && fromSimulation) {
            s.streams.giveBack(previous);
        }
    }

    // ------------------------------------------------------------ local settings and the camera (SOS-23)

    /** A setting that changes the simulation: this PC's value without a session, the shared value with one. */
    public static int simulationValue(int local, int shared) {
        return Engine.session() == null ? local : shared;
    }

    /** Whether simulation code may look at this PC's camera (only without a session). */
    public static boolean cameraMatters() {
        return Engine.session() == null;
    }

    // ------------------------------------------------------------ local UI state the simulation reads (SOS-32)

    /**
     * Whether the battle view is open. The simulation asks it inside the step (10 game files: which resources update,
     * births, entry, weather, disease...): with a session the answer is the same on every PC, whether a battle is
     * running. The UI asks it outside the step and gets this PC's own view, as in vanilla. (A desync class found by
     * timjrobinson/songs-of-syx-multiplayer.)
     */
    public static boolean battleView(boolean localViewOpen, boolean battleRunning) {
        Session s = Engine.session();
        if (s != null && s.streams.isSimulationThread()) {
            // a local battle's world part runs as on every other PC, where no battle runs (SOS-93)
            return battleRunning && !(s.part == StepParts.WORLD_PART && s.localRuns());
        }
        return localViewOpen;
    }

    /**
     * A frame's game update took this long (for the timing measurements; kept per session). Its steps are over: this
     * PC's room plan goes back for the UI and the renderer (ADR 0003), before the queued player actions run.
     */
    public static void frameUpdated(long nanos) {
        Session s = Engine.session();
        if (s == null) {
            Engine.vanillaFrameUpdated(nanos);
        }
        if (s != null) {
            s.lastFrameUpdateNanos = nanos;
            s.plans().restore();
            if (s.plans().inGame() && s.planSaver != GAME.saver()) { // game saves leave the room plan out (ADR 0003)
                s.planSaver = GAME.saver(); // a load makes a new game and saver
                GAME.saver().onBeforeSave(path -> gameSave(true));
                GAME.saver().onAfterSave(path -> gameSave(false));
            }
            Runnable action;
            while ((action = s.betweenSteps.poll()) != null) {
                action.run();
            }
        }
    }

    /** This PC's room plan and its stash around the steps (ADR 0003), for the room placer's commands. */
    public static PlanStash planStash() {
        return Engine.session().plans();
    }

    /** This PC's player's banner draft (SOS-32), for the profile's banner editor. */
    public static BannerDraft bannerDraft() {
        return Engine.session().bannerDraft;
    }

    /**
     * The world step opened the world-battle prompt: {@code decides} is the battle, siege or result it decides, and
     * {@code close} hides it. Kept for the decision command (SOS-35, {@code cmd.WorldBattles}). {@code timeout} is the
     * answer given when nobody answers in time, and {@code armies} wait in place until then (SOS-45).
     */
    public static boolean worldPromptOpened(Object decides, Runnable close, Runnable timeout, int[] armies) {
        Session s = Engine.session();
        if (s == null) {
            return true;
        }
        s.worldPrompt = decides;
        s.worldPromptClose = close;
        s.worldPromptTimeout = timeout;
        s.worldPromptArmies = armies;
        // a battle's result asks the battle's human on every PC; it opens outside the world part (plan 0006)
        s.worldPromptHuman = s.battle != null ? s.battle.human
                : s.part == StepParts.WORLD_PART ? s.currentHuman : s.cityHuman();
        if (s.battle != null && s.battle.other >= 0 && decides instanceof world.battle.spec.WBattleResult) {
            // between two humans the winner chooses (SOS-83): army 0's human on a victory, else the other human
            world.battle.spec.WBattleResult r = (world.battle.spec.WBattleResult) decides;
            boolean army0Won = r.result == world.battle.spec.BATTLE_RESULT.VICTORY;
            int[] winners = s.battle.roster.stillIn(army0Won ? 0 : 1);
            int lead = winners.length > 0 ? winners[0] : army0Won ? s.battle.human : s.battle.other;
            s.worldPromptHuman = lead;
            s.battleOutcome = new BattleOutcome(s.clock.step(), lead, army0Won ? s.battle.other : s.battle.human,
                    s.battle.roster.onSide(army0Won ? 1 : 0), r.result == world.battle.spec.BATTLE_RESULT.RETREAT
                            || s.battle.army1Retreat, army0Won ? r.player.losses() : r.enemy.losses(),
                    army0Won ? r.enemy.losses() : r.player.losses());
        }
        if (s.shares != null && decides instanceof world.battle.spec.WBattleResult) {
            s.worldPromptHuman = s.shares.human();
        }
        s.worldPromptOther = s.worldPromptOtherNext;
        s.worldPromptOtherNext = -1;
        s.worldPromptSally = s.worldPromptSallyNext;
        s.worldPromptSallyNext = -1;
        s.allies = s.alliesNext;
        s.allyAnswers = new int[s.allies.length];
        s.alliesNext = Session.NO_ARMIES;
        s.worldPromptReady = 0;
        s.pvpEngageAt = -1;
        // the prompt ends a view (SOS-82): both humans' between two humans (SOS-83)
        s.endView(s.worldPromptHuman, s.clock.step(), View.GAME, "A battle needs your answer.");
        if (s.worldPromptOther >= 0) {
            s.endView(s.worldPromptOther, s.clock.step(), View.GAME, "A battle needs your answer.");
        }
        s.promptTimer.open();
        return s.worldPromptHuman == s.localHuman || s.worldPromptOther == s.localHuman;
    }

    /**
     * In the world part, just before a battle between two humans' armies opens its prompt ({@code Resolver}): the
     * prompt asks {@code other} too, the defender, besides the current human, the attacker (SOS-83).
     */
    public static void worldPromptAlsoAsks(int other) {
        Session s = Engine.session();
        if (s != null) {
            s.worldPromptOtherNext = other;
        }
    }

    /** In the world part, just before such a prompt opens: the humans on the two sides, who may be allies to ask (SOS-118). */
    public static void worldPromptAllies(int[] a, int[] b) {
        Session s = Engine.session();
        if (s != null) {
            int second = s.worldPromptOtherNext >= 0 ? s.worldPromptOtherNext : s.worldPromptSallyNext;
            s.alliesNext = BattleAllies.asked(s, s.currentHuman, second, a, b);
            s.alliesSeen = "step " + s.clock.step() + ": human " + s.currentHuman + ", second " + second + ", sides "
                    + java.util.Arrays.toString(a) + " " + java.util.Arrays.toString(b) + ", asked "
                    + java.util.Arrays.toString(s.alliesNext);
        }
    }

    /** Test tooling: the last prompt's ally question, as {@link #worldPromptAllies} saw it; empty before any. */
    public static String worldPromptAlliesSeen() {
        Session s = Engine.session();
        return s == null ? "" : s.alliesSeen;
    }

    /** Patch 15, the siege poll: a sally's siege is built from here to {@link #sallyPollEnd} (SOS-170). */
    public static void sallyPollStart() {
        Session s = Engine.session();
        if (s != null) {
            s.sallyPolling = true;
            s.sallyEmpty = false;
        }
    }

    /** Patch 15, the resolver: true while a sally's siege is built. */
    public static boolean sallyPolling() {
        Session s = Engine.session();
        return s != null && s.sallyPolling;
    }

    /** Patch 15, the resolver: the sally found no men on the defender's side, so nobody is asked. */
    public static void sallyEmpty() {
        Session s = Engine.session();
        if (s != null) {
            s.sallyEmpty = true;
        }
    }

    /** Patch 15, the siege poll: the sally's siege is built; the human in {@code slot} hears of one with nobody (SOS-170). */
    public static void sallyPollEnd(int slot) {
        Session s = Engine.session();
        if (s == null) {
            return;
        }
        if (s.sallyEmpty && slot >= 0) {
            s.notice(Notice.SALLY_EMPTY, slot, slot, 0);
        }
        s.sallyPolling = false;
        s.sallyEmpty = false;
    }

    /** Patch 15, a field battle's auto-resolve: see {@link Session#autoResolveCounts}; every human without a session. */
    public static boolean autoResolveCounts(int asked, int slot) {
        Session s = Engine.session();
        return s == null || s.autoResolveCounts(asked, slot);
    }

    /** Inside the ally's answer: true when the prompt asked the current human and this is their first answer (SOS-118). */
    public static boolean worldPromptAllyAnswer(boolean join) {
        Session s = Engine.session();
        if (s == null || s.worldPrompt == null) {
            return false;
        }
        for (int i = 0; i < s.allies.length; i++) {
            if (s.allies[i] == s.currentHuman && s.allyAnswers[i] == 0) {
                s.allyAnswers[i] = join ? 1 : 2;
                if (s.worldPromptReady == 3 && s.alliesAnswered()) {
                    worldPromptEngageNext();
                }
                return true;
            }
        }
        return false;
    }

    /** True while the open prompt waits for this PC's player to answer Join or Stay out. */
    public static boolean worldPromptAsksAlly() {
        Session s = Engine.session();
        if (s == null || s.worldPrompt == null) {
            return false;
        }
        for (int i = 0; i < s.allies.length; i++) {
            if (s.allies[i] == s.localHuman && s.allyAnswers[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /** Inside the defender's Fight of a sally: true when it waits for allies who haven't answered yet (SOS-118). */
    public static boolean worldPromptWaitsForAllies() {
        Session s = Engine.session();
        if (s.alliesAnswered()) {
            return false;
        }
        s.worldPromptReady = 3;
        return true;
    }

    /** Patch 15: true while a battle between humans engages or runs. */
    public static boolean battleShares() {
        Session s = Engine.session();
        return s != null && s.roster() != null;
    }

    /** Patch 15, a battle's side as it engages: true for a human who isn't in the battle (SOS-118). */
    public static boolean battleStaysOut(game.faction.Faction f) {
        Session s = Engine.session();
        return f instanceof Player && s.roster().commander(f.index()) < 0;
    }

    /** Patch 15: a side's division slots, see {@link BattleRules#slots}. */
    public static int[] battleSlots(int[] wanted, int slots) {
        return BattleRules.slots(wanted, slots);
    }

    /** Patch 15, at Engage on every PC: each division's human, army by army (SOS-118). */
    public static void battleOwners(int[] player, int[] enemy) {
        if (battleShares()) {
            BattleAllies.owners(Engine.session().roster(), player, enemy);
        }
    }

    /** Patch 99, the deployment: the groups side {@code player} stands in. */
    public static int battleGroups(boolean player) {
        Session s = Engine.session();
        return s == null || s.roster() == null || s.roster().owners == null ? 1 : BattleAllies.groups(s.roster(), player ? 0 : 1);
    }

    public static int battleGroup(boolean player, int di) {
        Session s = Engine.session();
        return s == null || s.roster() == null || s.roster().owners == null ? 0 : BattleAllies.group(s.roster(), player ? 0 : 1, di);
    }

    public static int battleGroupOffset(boolean player, int g) {
        Session s = Engine.session();
        return battleGroups(player) == 1 ? 0 : BattleAllies.groupOffset(s.roster(), player ? 0 : 1, g);
    }

    /** Patch 99, the result: what the armies that left before the end kept (SOS-118). */
    public static void battleLeft(settlement.stats.Induvidual[][] player, int[] enemy) {
        Session s = Engine.session();
        if (s != null && s.roster() != null) {
            BattleAllies.survivors(s.roster(), player, enemy);
        }
    }

    /** Patch 15, a result accepted: true for a human who left the field while their ally fought on (SOS-118). */
    public static boolean battleLeft(game.faction.Faction f) {
        Session s = Engine.session();
        if (s == null || f == null) {
            return false;
        }
        for (int h : s.resultLeft) {
            if (h == f.index()) {
                return true;
            }
        }
        return false;
    }

    /** Each commander's divisions, men and a boost in the battle, for the rig and the log. */
    public static String battleOwnersLine() {
        Session s = Engine.session();
        return s == null || s.roster() == null || s.roster().owners == null ? "no battle" : BattleAllies.line(s.roster());
    }

    /** Patch 15, Accept of a result: the winner it's from when several humans share it, else -1. */
    public static int resultShareHuman(world.battle.spec.WBattleResult r) {
        Session s = Engine.session();
        return s == null || s.shares == null ? -1 : s.shares.human();
    }

    /** Patch 15, after a share shipped: true when the next winner's window is to open, its share in the result. */
    public static boolean resultShareNext(world.battle.spec.WBattleResult r) {
        Session s = Engine.session();
        if (s.shares.next()) {
            s.shares.fill(r.capturedRaces, r.lostResources);
            return true;
        }
        s.shares = null;
        return false;
    }

    /**
     * Patch 15, a real-time battle's result accepted, and the assault's outcome: {@code lost} of the army's men died, and
     * their gear goes with them, as vanilla's auto-resolve takes it. Vanilla's real-time result resolves only the men, so
     * a beaten army kept every dead man's gear, and once it was removed with no men, a caravan shipped it all home as
     * spoils (owner, 2026-11-18; SOS-225). In a session only; inside the step, alike on every PC.
     */
    public static void deadGear(WArmy a, int lost) {
        if (Engine.session() == null || a == null || !a.added()) {
            return;
        }
        int men = world.army.AD.men(null).get(a);
        for (world.army.ADSupply su : world.army.AD.supplies().all) {
            int am = BattleRules.deadGear(su.current().get(a), lost, men);
            if (am > 0) {
                su.current().inc(a, -am);
            }
        }
    }

    /** Patches 14 and 15: true for a human fighting as an ally in the battle running now. */
    public static boolean battleAlly(game.faction.Faction f) {
        Session s = Engine.session();
        BattleRoster r = s == null ? null : s.running();
        return r != null && r.ally(f.index());
    }

    /** Patch 14: the ally who owns the division, or -1. */
    public static int allyOf(game.battle.div.Div d) {
        Session s = Engine.session();
        BattleRoster r = s == null ? null : s.running();
        if (r == null) {
            return -1;
        }
        int o = r.owners[d.index()];
        return o >= 0 && r.ally(o) ? o : -1;
    }

    public static int allyOf(settlement.stats.Induvidual i) {
        game.battle.div.Div d = settlement.stats.STATS.BATTLE().DIV.get(i);
        return d == null ? -1 : allyOf(d);
    }

    /** The faction a soldier fights for by bonuses: their division's ally, or their side's. */
    public static game.faction.Faction boostFaction(settlement.stats.Induvidual i) {
        int a = allyOf(i);
        return a >= 0 ? FACTIONS.getByIndex(a) : i.faction();
    }

    public static game.faction.Faction boostFaction(game.battle.div.Div d) {
        int a = allyOf(d);
        return a >= 0 ? FACTIONS.getByIndex(a) : d.faction();
    }

    /** Patch 15: army 1's slot stands for its human, for a value the world holds. */
    public static game.faction.Faction boostFaction(game.faction.Faction f) {
        game.faction.Faction h = f == null ? null : battleArmy1Human(f);
        return h != null ? h : f;
    }

    /** Patch 99: the division's human when their values come from a report: an ally, or army 1's; else -1. */
    public static int reportOwner(game.battle.div.Div d) {
        Session s = Engine.session();
        BattleRoster r = s == null ? null : s.running();
        if (r == null) {
            return -1;
        }
        int o = r.owners[d.index()];
        return o >= 0 && o != r.commanders[0] ? o : -1;
    }

    public static int reportOwner(settlement.stats.Induvidual i) {
        game.battle.div.Div d = settlement.stats.STATS.BATTLE().DIV.get(i);
        return d == null ? -1 : reportOwner(d);
    }

    /**
     * In the world part, just before a human's garrison is asked to sally ({@code Resolver.besige}): the besieger is the
     * human {@code besieger}, so the sally is a battle between two humans, built by the defender's PC (SOS-83).
     */
    public static void worldPromptSallyAgainst(int besieger) {
        Session s = Engine.session();
        if (s != null) {
            s.worldPromptSallyNext = besieger;
        }
    }

    /** The besieging human the open sally prompt is against, a battle between two humans; -1 for none (SOS-83). */
    public static int worldPromptSally() {
        Session s = Engine.session();
        return s == null || s.worldPrompt == null ? -1 : s.worldPromptSally;
    }

    /**
     * Patch 99, the deploy panel (owner, 2026-11-19): in a battle with several commanders its button reads Ready, then
     * Waiting once this PC's player pressed it, and stays until the battle starts; null keeps Start.
     */
    public static String deployLabel() {
        Session s = Engine.session();
        return s == null ? null : s.deployLabel();
    }

    /** The deploy panel's Start, pressed on this PC and sent (owner, 2026-11-19): its button waits from now. */
    public static void deployPressed() {
        Session s = Engine.session();
        if (s != null) {
            s.deployPressed();
        }
    }

    /** Inside the Start command: true when the battle may start; between two humans once both pressed it (SOS-83). */
    public static boolean battleDeployReady() {
        Session s = Engine.session();
        return s == null || s.deployReady(s.ai().applyingPc());
    }

    /** Inside the speed vote's command: true when the PC giving it commands the battle (spec §8). */
    /** Inside the morale test command (SOS-162): army 0 or 1 of this PC's battle has its morale held from now. */
    public static void battleMoraleHeld(int army) {
        Engine.session().moraleArmy = army;
    }

    public static boolean battleSpeedVote(double speed) {
        Session s = Engine.session();
        return s != null && s.battleVote(s.ai().applyingPc(), speed);
    }

    /** The other human the open world-battle prompt asks, between two humans; -1 for none (SOS-83). */
    public static int worldPromptOther() {
        Session s = Engine.session();
        return s == null ? -1 : s.worldPromptOther;
    }

    /** Inside the Retreat command: the army it retreats (0 or 1), or -1 when the PC giving it commands neither (SOS-83). */
    public static int battleRetreatSide() {
        Session s = Engine.session();
        return s == null ? 0 : s.retreatSide(s.ai().applyingPc());
    }

    /** Inside the Retreat command: see {@link Session#armyLeaves}. */
    public static boolean battleArmyLeaves() {
        Session s = Engine.session();
        return s != null && s.roster() != null && s.armyLeaves();
    }

    /** In the battle's result, built inside the step: army 1 retreated, in a battle between two humans (SOS-83). */
    public static boolean battleArmy1Retreats() {
        Session s = Engine.session();
        return s != null && s.battle != null && s.battle.army1Retreat;
    }

    /** True when the result's winner chooses captives and spoils: army 0's human, or army 1's between two humans (SOS-116). */
    public static boolean resultWon(world.battle.spec.WBattleResult r) {
        return r.result == world.battle.spec.BATTLE_RESULT.VICTORY || resultArmy1(r);
    }

    /** True when {@code r} is a battle's between two humans, won by the second army, whose human answers it. */
    public static boolean resultArmy1(world.battle.spec.WBattleResult r) {
        Session s = Engine.session();
        return s != null && s.army1Result == r;
    }

    /** Patch 15, as a battle's result opens, before its record goes (SOS-116). */
    public static void battleResult(world.battle.spec.WBattleResult r, boolean army0Lost, int[] men0, int[] men1) {
        Session s = Engine.session();
        if (s == null || s.roster() == null) {
            return;
        }
        if (army0Lost && battleBetweenHumans()) {
            s.army1Result = r;
        }
        BattleAllies.shares(s, r, army0Lost, men0, men1);
    }

    /**
     * The battle map's victory or defeat panel, opened inside the step with army 0's {@code title}: on the PC that
     * commands army 1 in a battle between two humans, the other one, as that player won or lost. Display only (SOS-83).
     */
    public static CharSequence concludeTitle(CharSequence title, boolean army0Won, CharSequence victory, CharSequence defeat) {
        Session s = Engine.session();
        if (s == null || s.battle == null || s.battle.other < 0 || s.roster().commander(s.localHuman) < 0
                || s.roster().sides[s.roster().commander(s.localHuman)] != 1) {
            return title;
        }
        return army0Won ? defeat : victory;
    }

    /** True while a battle between two humans' armies runs, from Engage to the return (SOS-83). */
    public static boolean battleBetweenHumans() {
        Session s = Engine.session();
        return s != null && s.battle != null && s.battle.other >= 0;
    }

    /**
     * Patch 99-allies, {@code BattleStateGenArmy.placeThrone} and {@code BattleStateGenerator} (owner, 2026-11-19): a battle
     * between two players has no throne; a player's throne matters only in an assault on their capital. Nothing is built,
     * but the throne's spot is set to tile {@code tx, ty}, where vanilla would build it, so the camera and the battle AI
     * that read {@code THRONE.coo()} see what they did. World state, the same on every PC. True when the throne is left out.
     */
    public static boolean battleThroneOff(int tx, int ty) {
        if (!battleBetweenHumans()) {
            return false;
        }
        sosdet.game.GameThrone.spot(tx, ty);
        return true;
    }

    /**
     * In a battle between two humans, loaded: when {@code f} is army 1's faction ({@code FACTIONS.otherFaction()}, an
     * NPC in vanilla), the other human, whose reported values army 1 fights with; otherwise null (SOS-83).
     */
    public static Faction battleArmy1Human(Object f) {
        Session s = Engine.session();
        if (s == null || s.battle == null || s.battle.otherReport == null || s.battle.awaiting || f != FACTIONS.otherFaction()) {
            return null;
        }
        return FACTIONS.getByIndex(s.battle.other);
    }

    /**
     * In the battle's placer: whether army 1 may stand on tile {@code tx, ty} while deploying, in a battle between two
     * humans: inside army 0's deployment area turned about the map's centre (owner, 2026-10-27; SOS-83).
     */
    public static boolean deployMirrorHolds(snake2d.util.datatypes.RECTANGLE bounds, int tx, int ty) {
        return bounds.holdsPoint(2 * settlement.main.SETT.TILE_BOUNDS.cX() - tx, 2 * settlement.main.SETT.TILE_BOUNDS.cY() - ty);
    }

    /** True while the open world-battle prompt is a battle between two humans' armies: Fight only (SOS-83). */
    public static boolean worldPromptBetweenHumans() {
        Session s = Engine.session();
        return s != null && s.worldPrompt != null && s.worldPromptOther >= 0;
    }

    /**
     * Inside the step: the current human pressed Fight in a battle between two humans. When both have, the battle
     * engages at the next step, which the hold before battles sees coming (SOS-70, SOS-83).
     */
    public static void worldPromptFight() {
        Session s = Engine.session();
        s.worldPromptReady |= s.currentHuman == s.worldPromptHuman ? 1 : 2;
        if (s.worldPromptReady == 3 && s.alliesAnswered()) {
            worldPromptEngageNext();
        }
    }

    /** True when a sally's Fight waits for allies, so its time-out still fights (SOS-118). */
    public static boolean worldPromptFought() {
        Session s = Engine.session();
        return s != null && s.worldPromptReady == 3;
    }

    /** Inside the step: the battle between two humans engages at the next step, answered or not (SOS-83). */
    public static void worldPromptEngageNext() {
        Session s = Engine.session();
        if (s.pvpEngageAt < 0) {
            s.pvpEngageAt = s.clock.step() + 1;
            s.promptTimer.close();
        }
    }

    /**
     * The world-battle prompt's "already open" test: with a session the engine's, the same on every PC, since only the
     * asked human's PC shows the dialog (SOS-46); without one the dialog's own.
     */
    public static boolean worldPromptBlocked(boolean dialogOpen) {
        Session s = Engine.session();
        return s == null ? dialogOpen : s.worldPrompt != null;
    }

    /** True when the open world-battle prompt asks this PC's human (the rig answers only those). */
    public static boolean worldPromptHere() {
        Session s = Engine.session();
        return s == null || s.worldPrompt == null || s.worldPromptHuman == s.localHuman || s.worldPromptOther == s.localHuman;
    }

    /** Inside a command: true when it acts for the human the open world-battle prompt asks (SOS-46). */
    public static boolean worldPromptAnswerer() {
        Session s = Engine.session();
        return s == null || s.currentHuman == s.worldPromptHuman || (s.worldPromptOther >= 0 && s.currentHuman == s.worldPromptOther);
    }

    /** True in a session's step: a yes/no the simulation asks is kept, and answered by command (cmd.StepPrompts). */
    public static boolean stepPromptsKept() {
        return Engine.session() != null && !outsideStep();
    }

    /**
     * The step asks a yes/no: keeps its actions; returns its key (the step and its order in the step), the same on every
     * PC for a world question. A city question (asked in the city part, on its own PC only) counts apart, keys 32 to 63
     * of its step. Returns -1 when this PC doesn't show it: a world question to another PC's human (SOS-46).
     */
    public static long stepPromptOpened(Object yes, Object no) {
        Session s = Engine.session();
        long step = Engine.step();
        if (s.stepPromptStep != step) {
            s.stepPromptStep = step;
            s.stepPromptsInStep = 0;
            s.stepCityPromptsInStep = 0;
        }
        boolean world = s.part == StepParts.WORLD_PART;
        int n = world ? s.stepPromptsInStep++ : 32 + s.stepCityPromptsInStep++;
        if (n >= (world ? 32 : 64)) {
            throw new IllegalStateException("SOSDET: more than 32 " + (world ? "world" : "city") + " questions in step " + step);
        }
        long key = step * 64 + n;
        int human = world ? s.currentHuman : s.cityHuman(); // a viewed city's questions are its owner's (SOS-82)
        if (world) {
            s.endView(human, step, View.GAME, "A question needs your answer."); // a world question ends its human's view
        }
        s.stepPrompts.put(key, new Object[] {yes, no, human});
        if (human != s.localHuman) {
            return -1;
        }
        s.stepPromptShown = key; // the game's dialog shows one question: the last one asked
        return key;
    }

    /** True when the question's key is a world question's (asked in the world part, kept on every PC). */
    public static boolean stepPromptWorld(long key) {
        return key % 64 < 32;
    }

    /** The kept question this PC's dialog shows, or -1. */
    public static long stepPromptShown() {
        Session s = Engine.session();
        return s == null ? -1 : s.stepPromptShown;
    }

    /** This PC's dialog no longer shows that question: its player answered it, or another PC's answer applied. */
    public static void stepPromptHidden(long key) {
        Session s = Engine.session();
        if (s != null && s.stepPromptShown == key) {
            s.stepPromptShown = -1;
        }
    }

    /** The oldest kept question to this PC's human, or -1 (the rig answers it). */
    public static long stepPromptOldest() {
        Session s = Engine.session();
        long oldest = -1;
        if (s != null) {
            for (java.util.Map.Entry<Long, Object[]> e : s.stepPrompts.entrySet()) {
                long key = e.getKey();
                if ((Integer) e.getValue()[2] == s.localHuman && (oldest < 0 || key < oldest)) {
                    oldest = key;
                }
            }
        }
        return oldest;
    }

    /**
     * The answer command takes the kept question: the chosen action, or null when it is gone or has none. A world
     * question's answer applies only from the human it asks (inside the world command, the current human); another's
     * is skipped and the question stays (SOS-46).
     */
    public static Object stepPromptTake(long key, boolean yes) {
        Session s = Engine.session();
        Object[] actions = s == null ? null : s.stepPrompts.get(key);
        if (actions == null || stepPromptWorld(key) && (Integer) actions[2] != s.currentHuman) {
            return null;
        }
        s.stepPrompts.remove(key);
        return actions[yes ? 0 : 1];
    }

    // ------------------------------------------------------------ map battles (SOS-32)

    /**
     * A map battle ends inside the step, and the game saved before it loads next (the loader runs between frames): the
     * steps hold until then, and the load continues at this step, on every PC alike. A restart loads the battle as
     * generated the same way (SOS-41).
     */
    public static void battleLeaving() {
        Session s = Engine.session();
        if (s != null) {
            s.battleLeaving = true;
            GAME.BATTLE_THREADS().pause(); // the battle being replaced keeps no job running (the host's general)
        }
    }

    /**
     * After the load that ends a map battle: the result prompt opens, and the survivors and captives are counted, on a
     * stream seeded from the seed and the step, so every PC draws the same.
     */
    public static void battleReturned(Runnable afterExit) {
        Session s = Engine.session();
        if (s == null) {
            afterExit.run();
            return;
        }
        s.streams.enter();
        s.streams.reseed(s.battleSeed(s.clock.step()));
        try {
            afterExit.run();
        } finally {
            s.streams.leave();
        }
        if (s.battle != null && !s.battle.awaiting) {
            double before = s.battle.speedBefore;
            s.battle = null; // every PC is back in its own city: the reports go on (plan 0006)
            s.battleSpeed(before); // the world's speed comes back (spec §8)
            GAME.SPEED.speedSet(before); // the save's speed isn't the player's: no change to send
            s.seenSpeed = before;
            Engine.feedHeldReports(s);
        }
    }

    /**
     * Own-city mode, the world-battle prompt's Engage, inside the world part on every PC (plan 0006): the battle of
     * {@code human}. Every PC saves its own city and generates a battle, on a stream of its own: only the battle PC's
     * is kept, which every PC then loads ({@link Engine#battleIn}). The world stream goes on alike after it: reseeded,
     * its draw count put back. No step runs past this one until the battle is loaded.
     */
    public static void ownCityEngage(int human, Runnable engage) {
        ownCityEngage(human, -1, engage);
    }

    /** {@link #ownCityEngage(int, Runnable)} for a battle between two humans: {@code other} commands army 1 (SOS-83). */
    public static void ownCityEngage(int human, int other, Runnable engage) {
        Session s = Engine.session();
        long step = s.clock.step();
        if (s.localBattles && other < 0) {
            // against NPCs: on the human's PC only, the world running on (SOS-93). Every PC runs vanilla's Engage, which
            // keeps the two sides for the result; the battle PC's generation waits for the freeze step
            LocalBattle b = s.localEngage(step, human);
            b.armies = BattleAllies.inBattle(b.roster, b.armies);
            for (int c = 0; c < b.roster.commanders.length; c++) {
                b.roster.reports[c] = s.reports(b.roster.commanders[c]).current();
            }
            long worldDraws = s.streams.worldDraws();
            s.engaging = b;
            s.streams.reseed(s.battleSeed(step));
            try {
                engage.run();
            } finally {
                s.engaging = null;
                s.streams.reseed(s.afterEngageSeed(step));
                s.streams.worldDraws(worldDraws);
            }
            return;
        }
        if (other >= 0) {
            s.notice(Notice.BATTLE, human, other, 0);
        }
        OwnBattle b = new OwnBattle(step, human, s.pcOf(human), other, s.streams.worldDraws(), s.alliesJoined(human));
        b.otherReport = other >= 0 ? s.reports(other).current() : null; // a battle load clears the reports (SOS-83)
        for (int c = 0; c < b.roster.commanders.length; c++) {
            b.roster.reports[c] = s.reports(b.roster.commanders[c]).current();
        }
        b.speedBefore = s.clock.agreedSpeed();
        s.battle = b;
        s.battleSpeed(1); // as vanilla's battle opens; then the commanders' vote (spec §8)
        s.battleEndsViews(step); // every PC loads the battle: no view lives through it (SOS-82)
        s.streams.reseed(s.battleSeed(step));
        try {
            engage.run();
        } finally {
            s.streams.reseed(s.afterEngageSeed(step));
            s.streams.worldDraws(b.worldDraws);
        }
    }

    /** The human the open world-battle prompt asks (SOS-46); read before a decision closes it. */
    public static int worldPromptHuman() {
        Session s = Engine.session();
        return s == null ? 0 : s.worldPromptHuman;
    }

    /** True while the engine itself loads a battle save ({@link Engine#battleIn}), which no hook turns into a command. */
    public static boolean battleLoadingNow() {
        Session s = Engine.session();
        return s != null && s.battleLoading;
    }

    /** True in own-city mode from a battle's Engage until every PC is back in its city (plan 0006). */
    public static boolean ownCityBattle() {
        Session s = Engine.session();
        return s != null && s.battle != null;
    }

    /** True once a map battle has ended in this step: no other end, retreat or close, applies after it. */
    public static boolean battleOver() {
        Session s = Engine.session();
        return s != null && s.battleLeaving;
    }

    /** The step opened the battle's victory or defeat panel: its close, kept for the conclude command. */
    public static void battleConcludeOpened(Runnable close) {
        Session s = Engine.session();
        if (s != null) {
            s.battleConclude = close;
        }
    }

    /** True while the battle's victory or defeat panel is open and its Close not yet applied (the rig answers it). */
    public static boolean battleConcludeOpen() {
        Session s = Engine.session();
        return s != null && s.battleConclude != null;
    }

    /** The conclude command takes the open panel's close, or null when none is open. */
    public static Runnable battleConcludeTake() {
        Session s = Engine.session();
        Runnable close = s == null ? null : s.battleConclude;
        if (s != null) {
            s.battleConclude = null;
        }
        return close;
    }

    /** What the open world-battle prompt decides, or null. */
    public static Object worldPrompt() {
        Session s = Engine.session();
        return s == null ? null : s.worldPrompt;
    }

    /** A decision command closes the world-battle prompt, inside the step on every PC. */
    public static void worldPromptClose() {
        Session s = Engine.session();
        if (s == null || s.worldPrompt == null) {
            return;
        }
        Runnable close = s.worldPromptClose;
        s.worldPrompt = null;
        s.worldPromptClose = null;
        s.worldPromptTimeout = null;
        s.closedPromptArmies = s.worldPromptArmies; // a local battle's Engage keeps them waiting (SOS-93)
        s.worldPromptArmies = Session.NO_ARMIES;
        s.worldPromptOther = -1;
        s.worldPromptOtherNext = -1;
        s.worldPromptSally = -1;
        s.worldPromptSallyNext = -1;
        s.worldPromptReady = 0;
        s.pvpEngageAt = -1;
        s.promptTimer.close();
        close.run();
    }

    /** While a command or order is being applied: whether this PC's player gave it (ADR 0002, issuer feedback). */
    public static boolean issuedHere() {
        Session s = Engine.session();
        return s != null && s.ai().issuedHere();
    }

    /** The session's developer debug panels (plan 0024): null without a session, and the panels are then vanilla. */
    public static sosdet.game.cmd.DebugPanels debugPanels() {
        Session s = Engine.session();
        return s == null ? null : s.debugPanels();
    }

    /** True while this PC's player only watches (a viewer, a spectator): its commands would be dropped. */
    public static boolean watchOnly() {
        Session s = Engine.session();
        return s != null && s.ai().watchOnly();
    }

    /** The folder the mod set for this session's working saves (SOS-155); null: the game's saves folder. */
    public static Path workFolder() {
        Session s = Engine.session();
        return s == null ? null : s.workFolder;
    }

    /**
     * A working save by name ({@code __battle}, {@code __beforeBattle}...): in the mod's folder when it set one
     * (SOS-155), otherwise the game's own lookup in its saves folder, which wants the file to exist.
     */
    public static Path workSave(String name) {
        Path dir = workFolder();
        if (dir == null) {
            return PATHS.local().save().get(name);
        }
        return dir.resolve(name + PATHS.local().save().fileEnding());
    }

    /**
     * True with a session when the caller is not the simulation inside its step: the UI and rendering between steps,
     * or another thread (the host's AI general). Such a caller may read the simulation's caches but never refresh
     * them, move their cursors, or write the simulation's state while drawing (SOS-32).
     */
    public static boolean outsideStep() {
        Session s = Engine.session();
        return s != null && !s.streams.isSimulationThread();
    }

    /**
     * The room placement this PC's player is previewing, as the simulation reads it (farms, pastures, snow, overlays,
     * the environment map): never with a session, since only this PC has it.
     */
    public static boolean placementPreview(boolean localPreview) {
        return Engine.session() == null && localPreview;
    }

    /**
     * The city part's tile sweep, which does in a session what drawing did in vanilla (SOS-154, {@link CitySweep}): the
     * first tile of this step's slice. Without a session or outside the step {@link #citySweepTo} is 0: no sweep.
     */
    public static int citySweepFrom(int area) {
        return Engine.session() == null || outsideStep() ? 0 : CitySweep.from(step(), area);
    }

    /** One past the last tile of this step's sweep slice (see {@link #citySweepFrom}). */
    public static int citySweepTo(int area) {
        return Engine.session() == null || outsideStep() ? 0 : CitySweep.to(step(), area);
    }

    // ------------------------------------------------------------ world state between steps (SOS-35)

    /**
     * Whether a region's building levels read from this PC's upgrade draft ({@code RDLevelsTmp}): as vanilla, except
     * that the simulation inside its step reads the region's real levels.
     */
    public static boolean localDraft(boolean draftOpen) {
        Session s = Engine.session();
        return draftOpen && (s == null || !s.streams.isSimulationThread());
    }

    /**
     * The key of a cache the simulation reads that vanilla keys on the render frame: that frame without a session,
     * the step ({@code GAME.updateI()}) with one, so the step recomputes it however often this PC drew.
     */
    public static int cacheKey(int renderFrame) {
        return Engine.session() == null ? renderFrame : GAME.updateI();
    }

    /** This PC's developer launcher flag, as the simulation reads it: never set with a session. */
    public static boolean developerFlag(boolean local) {
        return Engine.session() == null && local;
    }

    /** A value that changes the simulation: this PC's without a session, the shared one with one. */
    public static double simulationValue(double local, double shared) {
        return Engine.session() == null ? local : shared;
    }

    /**
     * The races title {@code title} of {@code titles} counts, which vanilla scales its boosts by (patch 98, mod spec §5
     * Titles): {@code local}, this PC's profile's, without a session; with one, what the human holding {@code titles}
     * brought to the world ({@code GameTitles}), 0 for a human from before that or with nothing set. No allocation.
     */
    public static double titleRaces(PTitles titles, int title, double local) {
        if (Engine.session() == null) {
            return local;
        }
        for (int slot : humanSlots()) {
            if (FACTIONS.getByIndex(slot) instanceof Player p && p.titles == titles) {
                return GameTitles.get().races(slot, title);
            }
        }
        return 0;
    }

    /**
     * True with a session: where vanilla's result depends on what this PC did before (a sum never cleared, a deal read
     * from the UI's scratch copy), the game takes the route that depends on the shared state alone.
     */
    public static boolean sharedStateOnly() {
        return Engine.session() != null;
    }

    /**
     * True with a session: GAME.Warn and GAME.Error only log, on every PC alike. In vanilla they pause the game or
     * throw depending on this PC's DEVELOPER and DEBUG launcher flags.
     */
    public static boolean uniformWarnings() {
        return Engine.session() != null;
    }

    /**
     * A load has built the game and its view and is about to load the save. Building them can draw differently per
     * process (what the first game in a process builds lazily), so the save's own load starts from one seed again.
     */
    public static void loadViewBuilt() {
        Session s = Engine.session();
        if (s != null && s.loadSeed != 0) {
            RND.setSeed(s.loadSeed ^ LOAD_VIEW_SEED);
        }
    }

    // ------------------------------------------------------------ fixed random tables (B11, SOS-23)

    /**
     * The generator for the game's tile visiting order, filled once at class load. Fixed, so every process
     * visits tiles in the same order; this holds with or without a session.
     */
    public static Random tileOrderRandom() {
        return new Random(TILE_ORDER_SEED);
    }

    /**
     * A generator for one class's static initializer, the same in every process: its table never differs between PCs,
     * and loading the class (whenever that happens) draws nothing from the simulation's stream (SOS-32).
     */
    public static Random tableRandom(Class<?> owner) {
        return new Random(RANDOM_TABLE_SEED ^ owner.getName().hashCode());
    }

    /** The seed for random tile table number {@code table} (1, 2, ...), the same in every process. */
    public static long randomTableSeed(int table) {
        if (table < 1) {
            throw new IllegalArgumentException("SOSDET: random table " + table);
        }
        return RANDOM_TABLE_SEED + table;
    }
}
