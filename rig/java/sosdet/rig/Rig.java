package sosdet.rig;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import game.GAME;
import game.battle.state.BattleState;
import game.battle.state.BattleStateExiter;
import game.battle.state.BattleStateResult;
import game.battle.state.BattleStateSpec;
import game.battle.util.DIV_SPEC;
import game.battle.util.DivGeneration;
import game.faction.FACTIONS;
import game.faction.Faction;
import game.save.GameLoader;
import game.save.GameSaver;
import game.save.Savable;
import game.time.TIME;
import init.constant.Config;
import init.paths.PATHS;
import init.race.RACES;
import init.race.Race;
import script.SCRIPT;
import settlement.entity.ENTITY;
import settlement.entity.humanoid.Humanoid;
import settlement.main.SETT;
import settlement.stats.STATS;
import settlement.stats.colls.StatsBattle.StatTraining;
import settlement.stats.equip.EquipBattle;
import snake2d.util.datatypes.Rec;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import snake2d.util.misc.ACTION;
import snake2d.util.rnd.RND;
import snake2d.util.sets.KeyMap;
import snake2d.util.sets.LIST;
import sosdet.Engine;
import sosdet.game.GameHash;
import sosdet.game.GameResync;
import sosdet.rig.act.CopyActions;
import sosdet.rig.act.EmploymentActions;
import sosdet.rig.act.LawActions;
import sosdet.rig.act.MilitaryActions;
import sosdet.rig.act.NameActions;
import sosdet.rig.act.PromptAnswers;
import sosdet.rig.act.RoomActions;
import sosdet.rig.act.ToolActions;
import sosdet.rig.act.WorldActions;
import sosdet.hash.Desync;
import view.main.VIEW;

/**
 * SOSDET test rig: drives one game copy from a command file and logs one state hash per step. Test tooling
 * only, shipped in its own mod (SOSDET-rig) and never in a release (engine ADR 0001). {@code rig/rig.py}
 * runs several copies and compares them.
 *
 * <p>Commands in {@code %APPDATA%\songsofsyx\sosdet-rig\command.txt}, events in {@code events.jsonl},
 * hashes in {@code <tag>.csv}:
 * <pre>
 *   begin | end                         start or end an engine session
 *   loadseed &lt;n&gt;                       loads run on the simulation stream seeded with n (0: vanilla)
 *   holdworld &lt;0|1&gt;                     hold the world map still in the city view
 *   load &lt;save&gt;                         load a save
 *   generate &lt;seed&gt; &lt;menPerSide&gt; [artillery]  generate a field battle near the capital and save it as __battle;
 *                                       artillery pieces per side, spread over the artillery types
 *   loadbattle &lt;save&gt;                   load a battle save and enter its deployment
 *   seed &lt;n&gt;                            seed the simulation stream
 *   tracedraws &lt;steps&gt; [from]          debugging: record each simulation draw's call site for the last steps,
 *                                       from that step on (default: now)
 *   stallprofile                        debugging: during a step over 100 ms, record the stack every 50 ms, not once
 *   invade &lt;men&gt;                        the next city run starts an invasion of that many men at steps 1 and 2
 *   ai &lt;instep | host ID | peer ID&gt;    where the AI general runs; before the save loads (ID names the start)
 *   ailog &lt;host|peer&gt; &lt;file&gt;           after the load: the host appends its AI log to the file every frame,
 *                                       a peer reads what is new every frame
 *   run &lt;battle|city&gt; &lt;steps&gt; &lt;speed&gt; &lt;tag&gt;  battle: deploy as step 0; run that many steps (0: no last step),
 *                                       logging each
 *   vanilla &lt;battle|city&gt; &lt;seconds&gt; &lt;speed&gt; &lt;tag&gt;  no session: the game's own stepping, for the timing baseline
 *   hashes &lt;file&gt;                      after the load: append this copy's state hashes to the file every frame
 *   hashpeer &lt;pc&gt; &lt;file&gt;               and read another copy's; on the first desync the engine finds, write
 *                                       &lt;tag&gt;-desync.txt (the engine's report) and a desync event
 *   link &lt;ms&gt; &lt;jitter ms&gt;               what this copy reads from the others (AI log, orders, reports, hashes)
 *                                       arrives that late, plus up to the jitter, in order: a slow link (SOS-94)
 *   pace &lt;steps&gt;                        host: run at most that many steps past the slowest hashpeer (0: off);
 *                                       the slowest PC caps the speed (mod spec §4; the engine's, since SOS-42)
 *   followspeed                         every copy: its game speed follows the agreed one, and the host's governor
 *                                       lowers that to what the slowest copy holds (SOS-42)
 *   watchonly                           its player only watches: orders and commands clicked are dropped (SOS-15)
 *   commanders &lt;army0&gt; &lt;army1&gt;          host: who commands each army: a PC, "ai", or "A/B" (the army's divisions
 *                                       with men split in half, the first half A's; the artillery A's) (SOS-15)
 *   ordersout &lt;file&gt;                    peer: append its player's orders to the file every frame
 *   ordersfrom &lt;pc&gt; &lt;file&gt;             host: take in peer pc's orders from its file every frame
 *   state                               what a player sees: step, people, soldiers, credits, invasion, raider
 *   play &lt;action...&gt;                   as cmd, but a failed action is a "refused" event, not an error (LLM players)
 *   answerprompts                       the host's player answers every world-battle prompt (auto-resolve, occupy)
 *   answerprompts wait                  nobody answers a world-battle prompt: its time runs out (SOS-45)
 *   answerprompts engage &lt;steps&gt;        the same, but a field battle is fought on the battle map: Start, and Retreat
 *                                       that many steps after it (0: fight on), Close at its end (SOS-32)
 *   answerprompts engage &lt;steps&gt; restart &lt;steps&gt;  as above, and restart the battle once, that many steps after
 *                                       Start (SOS-41)
 *   showmessages                        the city's messages stay open (the played copy of --play)
 *   inbattle &lt;steps&gt; &lt;action...&gt;       a player action (as cmd), once, that many steps after a map battle's Start
 *                                       (SOS-41: a world command in a battle is skipped)
 *   nudge &lt;step&gt;                        forced desync: at that step, inside it, one soldier gets fatal injuries
 *   citynudge &lt;step&gt;                    forced city-only desync (engine ADR 0006): at that step, inside it, the grass
 *                                       of the map's middle tile grows by one on this copy only
 *   citydump &lt;step&gt; &lt;name&gt;             at that step, inside it: the save data of the first city part whose name
 *                                       contains &lt;name&gt; (spaces as _), to &lt;tag&gt;-citydump-&lt;step&gt;.bin
 *   cityparts &lt;step&gt;                    at that step, inside it: every city part's bytes, save time and hash, to
 *                                       &lt;tag&gt;-cityparts-&lt;step&gt;.txt (the city section, SOS city hash)
 *   resyncat &lt;step&gt; &lt;save&gt; &lt;state&gt;     host: hold the run at that step, save the resync there and load it
 *   resyncnow &lt;save&gt; &lt;state&gt;           host: save the resync at the current step and load it
 *   resyncload &lt;save&gt; &lt;state&gt;          peer: load the host's resync and run on from its step
 *   hold                                end a run at the current step
 *   hash                                the current battle and city hashes
 *   makehuman &lt;auto n|k,k&gt;              setup: NPC slots become humans (SOS-46); then save and load
 *   newworld &lt;seed&gt; auto &lt;n&gt;           setup: a fresh terrain and a world built around n humans (SOS-55); then save and load
 *   newworld &lt;seed&gt; carve &lt;n&gt;          setup by carving (SOS-187): a world around human 0, the others carved into it
 *   carveat &lt;inside|border|x,y&gt;        host: carve a city-state just before the next world resync save (SOS-184)
 *   carveeach &lt;inside|border|x,y&gt;      every copy: carve a city-state right after the next world resync load
 *   joinslot                          the slot a new human would take (SOS-189)
 *   addhuman X Y SAVE                 no session: a new human carved at X,Y, the game saved as SAVE (SOS-189)
 *   worldresyncnext &lt;step&gt; [uncarve]  a second world resync once the first is done; the host un-carves first
 *   wresyncsavegame &lt;file&gt;             save the game right after the next world resync load (SOS-184)
 *   uncarveremoved                      with ondesync resync: the host un-carves a gone human's city-state (SOS-188)
 *   humans                              the human slots and their state
 *   localhuman &lt;slot&gt;                   at step 0: this copy's human (SOS-46)
 *   savegame &lt;file&gt;                     save to the run folder
 *   roundtrip &lt;from&gt; &lt;to&gt;              load from, save to right after the load (no frame), compare the two
 * </pre>
 */
public final class Rig implements SCRIPT {

    @Override
    public CharSequence name() {
        return "SOSDET rig";
    }

    @Override
    public CharSequence desc() {
        return "Test rig for the SOSDET engine. Not for play.";
    }

    @Override
    public boolean isSelectable() {
        return false;
    }

    @Override
    public boolean forceInit() {
        return true;
    }

    /**
     * The rig's one instance per process. The game makes a new script instance for every load, which would lose a
     * run's state at a resync; test tooling only, so a static holder is fine here (engine rule: no mutable static).
     */
    private static Instance current;

    /**
     * Queues a scripted player's action to run outside the step, as the UI would (SOS-34). An action whose target is
     * missing in this save (a room type it doesn't have) is reported as a "cmdskipped" event instead of crashing the
     * game; nothing was captured, so the copies stay comparable. The one boundary for scripted actions: any runtime
     * exception, such as a game list answering null past its end for a bad index (PT4, PT5), is skipped the same way.
     */
    public static void later(Runnable action) {
        Engine.betweenSteps(() -> {
            try {
                action.run();
            } catch (RuntimeException e) {
                current.event("cmdskipped", "\"reason\":\"" + Instance.clean(e.getClass().getSimpleName() + ": " + e.getMessage()) + "\"");
            }
        });
    }

    /** A scripted action's observation, logged as a "note" event (not a failure). */
    public static void note(String text) {
        current.event("note", "\"text\":\"" + Instance.clean(text) + "\"");
    }

    @Override
    public SCRIPT_INSTANCE createInstance() {
        if (current == null) {
            current = new Instance();
        } else {
            current.attach();
        }
        return current;
    }

    private static final class Instance implements SCRIPT_INSTANCE {

        private static final int POLL_EVERY_FRAMES = 30;

        private final Path dir = Paths.get(System.getenv("APPDATA"), "songsofsyx", "sosdet-rig");
        private final Path commandFile = dir.resolve("command.txt");
        private final Path eventsFile = dir.resolve("events.jsonl");

        private static final long STALL_NANOS = 100_000_000; // the timing rule counts steps over 100 ms
        private static final long STALL_SAMPLE_MILLIS = 50; // with stallprofile, a long step's stack this often

        private int frames;
        private boolean running;
        private boolean city;
        private long lastStep;
        private String tag;
        private BufferedWriter log;
        private int invadeMen;
        /** The host's player answering world-battle prompts (answerprompts), or null. */
        private PromptAnswers prompts;
        /** The city's messages stay open for a human (showmessages): the played copy. */
        private boolean showMessages;
        /** A player action for inside the next map battle (inbattle), or null; the steps after Start; Start's step. */
        private String[] inBattleAction;
        private long inBattleAfter;
        private long inBattleFrom = -1;
        /** The draw trace starts at this step (-1: not waiting); tracing from the start would slow a long replay. */
        private long traceFrom = -1;
        private int traceSteps;
        private long started;
        // vanilla timing baseline: no session, the game's own sub-steps
        private boolean vanilla;
        private double gameSeconds;
        private double gameSecondsLeft;
        private long subSteps;
        // timing per frame (patch 91): the update time is known one frame late
        private BufferedWriter timing;
        private double frameGameSeconds;
        private double pendingGameSeconds = -1;
        // the AI log between host and peers, through a file
        private Path aiFile;
        private boolean aiHost;
        private long aiOffset;
        // the state hashes between copies, through files
        private Path hashFile;
        private final List<Path> hashPeers = new ArrayList<>();
        private final List<Integer> hashPeerPcs = new ArrayList<>();
        private long[] hashOffsets = new long[0];
        private boolean desyncReported;
        private boolean detailReported;
        /** Resyncs loaded: a desync after the first gets its own report file. */
        private int resyncs;
        private long nudgeStep = -1;
        private long cityNudgeStep = -1;
        private final List<Long> cityPartsSteps = new ArrayList<>();
        private long cityDumpStep = -1;
        private String cityDumpName;
        // pacing (SOS-38, in the engine since SOS-42): the host runs at most that many steps past its slowest peer
        private long paceLead;
        /** A slow link to the other copies (SOS-94): what this copy reads from them arrives late. */
        private final Link link = new Link();
        /** The speed line and the agreed speed last logged as events, and when the speed was last looked at. */
        private String speedNoticeSeen;
        private double speedSeen = -1;
        private long speedLookedAt;
        /** The watch-only drops last logged as an event. */
        private long watchedSeen;
        /** The entries skipped as not commanded by their source, last logged as an event. */
        private long notCommandedSeen;
        // the players' orders between peers and the host, through files (a peer's player acts too)
        private Path ordersOutFile;
        private final List<Path> ordersPeers = new ArrayList<>();
        private final List<Integer> ordersPeerPcs = new ArrayList<>();
        private long[] ordersOffsets = new long[0];
        // resync (SOS-30)
        private double speed;
        private long resyncStep = -1;
        private Path resyncSave;
        private Path resyncState;
        private long resyncLoadStarted;
        /** A game is attached (the first one), and one was loaded since the last frame (a map battle's end, SOS-32). */
        private boolean attached;
        private boolean reloaded;
        // world-only load (SOS-38 spike): copy 1 saves at worldStep, the loading copies load only worldKeys from it
        private long worldStep = -1;
        private boolean worldSaver;
        private boolean worldSelfLoad;
        private Path worldFile;
        private List<String> worldKeys = new ArrayList<>();
        // own-city mode (SOS-38 milestone 4): copy 1's reports to the followers through a file, the world hash per step;
        // with several humans (SOS-46) each copy's reports to every other copy
        private boolean ownCity;
        private Path reportsOutFile;
        private final List<Path> reportsIn = new ArrayList<>();
        private final List<Integer> reportsInPcs = new ArrayList<>();
        private long[] reportsOffsets = new long[0];
        // own-city battles (plan 0006): each copy's rig folder by PC, where the battle PC puts its battle save
        private final java.util.Map<Integer, Path> battleDirs = new java.util.HashMap<>();
        private long battleLoadedAt = -1;
        // the hold before a battle (SOS-70): each copy saves its game there, as the mod's campaign save will, then goes on
        private boolean battleHold;
        // a removed human (SOS-66): each slot's retirement, logged once with what it still owns
        private final boolean[] retiredSeen = new boolean[64];
        // a frozen human (SOS-193): each slot's freeze, logged once with what it still owns
        private final boolean[] frozenSeen = new boolean[64];
        // a rejoin (SOS-193): at the run's start, the world of a world resync's save goes in, then the slot thaws
        private Path rejoinWorld;
        private Path rejoinState;
        private int rejoinSlot = -1;
        // copy 1, with wresyncsavegame: the host's rejoin files right after that save (SOS-193)
        private boolean rejoinOut;
        // world resync (SOS-38): copy 1 saves at wresyncStep; every copy, copy 1 too, loads only the world from it
        private long wresyncStep = -1;
        private boolean wresyncSaver;
        private Path wresyncSave;
        private Path wresyncState;
        // carved city-states (SOS-184): copy 1 carves (or un-carves) just before it saves the world resync, and a second
        // world resync may follow at wresyncNext
        private long wresyncNext = -1;
        // every copy saves its game right after the world resync load (SOS-184: a fresh process resumes it)
        private String wresyncSaveGame;
        private String carveSpec;
        /** carveeach: every copy carves this itself right after the world resync's load (hot-join's restart route). */
        private String carveEachSpec;
        private boolean uncarveNext;
        // a city view (SOS-82): the host starts it at viewStep; the owner's copy writes its city to its rig folder, the
        // viewer's copy loads it and compares the owner's view hashes with its own
        private long viewStep = -1;
        /** Debugging (SOS-82): the step to dump the world's state at, reload this copy's game, and dump it again. */
        private long dumpReloadStep = -1;
        /** Debugging (SOS-82): the step to dump the world's state after, armed once the engine runs. */
        private long dumpAtStep = -1;
        private boolean dumpReloading;
        /** The path prefixes written back after the reload ({@code StateDump.restore}); none: two dumps instead. */
        private String[] dumpRestore = new String[0];
        private java.util.Map<String, Object> dumpSnapshot;
        private long viewEndStep = -1;
        /** A watch of a local battle (SOS-109): its start and end, in steps after the owner's battle froze; -1: none. */
        private long viewBattleAfter = -1;
        private long viewBattleEnd = -1;
        private long viewTapeOffset;
        private int viewViewer = -1;
        private int viewOwner = -1;
        /** A second viewer of the same owner (SOS-151): its slot, and its join, in steps after the view began; -1: none. */
        private int viewJoiner = -1;
        private long viewJoinAfter = -1;
        private long viewJoinStep = -1;
        private Path viewDir;
        private int viewSeen = -1;
        private long viewHashOffset;
        private boolean viewDesyncReported;
        private long viewNextStatus;
        private boolean viewTraced;
        private boolean viewTraceOn;
        /** The viewer's copy: it asked the host to end the view for a limit it hit ({@code view.close}). */
        private boolean viewCloseSent;
        /** The host's copy: it logged the end the viewer's copy asked for. */
        private boolean viewCloseTaken;
        /** The viewer's copy (SOS-82, M2): its frame stalls once for {@link #viewStallMs} at this step, to fall behind. */
        private long viewStallStep = -1;
        private long viewStallMs;
        private double viewCaughtUpSeen = -1;
        // the desync flow (SOS-53): what the host chooses at an engine's desync hold ("resync" or "exit"), or null
        private String onDesync;
        private sosdet.DesyncHold seenHold;
        // uncarveremoved (SOS-188): the host holds every copy for a world edit when a carved city-state's human is gone,
        // and un-carves it at the hold step before the world resync; the edit hold asked for and not yet loaded
        private boolean uncarveRemoved;
        private boolean editAsked;
        // stall sampler: the simulation thread's stack for every step over 100 ms
        private volatile Thread simThread;
        private volatile boolean sampling;
        private volatile boolean stallProfile;

        Instance() {
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot create " + dir, e);
            }
            attach();
        }

        /** Every game, the first and each one loaded after it, calls back after each update. */
        void attach() {
            reloaded = attached;
            attached = true;
            GAME.addAfterUpdate(new ACTION() {
                @Override
                public void exe() {
                    afterFrame();
                }
            });
            event("loaded", "\"session\":" + Engine.active());
        }

        /** Inside the step (a script updates before the city and the battle): the state as the previous step left it. */
        @Override
        public void update(double ds) {
            if (!running || ds <= 0) {
                return;
            }
            frameGameSeconds += ds;
            if (vanilla) {
                subSteps++;
                gameSeconds += ds;
                if (city && invadeMen > 0 && subSteps <= 2) {
                    invasion(subSteps);
                }
                return;
            }
            simThread = Thread.currentThread();
            long step = Engine.step();
            if (city && invadeMen > 0 && step <= 2) {
                invasion(step);
            }
            if (step == nudgeStep) {
                nudge();
            }
            if (step == cityNudgeStep) {
                int c = SETT.TWIDTH / 2;
                SETT.GRASS().grow(c, c, 1);
                event("citynudged", String.format(Locale.ROOT, "\"step\":%d,\"tile\":%d", step, c));
            }
            if (cityPartsSteps.contains(step)) {
                cityParts(step);
            }
            if (step == cityDumpStep) {
                cityDump(step);
            }
            try {
                log.write(step + "," + Long.toHexString(stateHash()) + "," + men() + ","
                        + TIME.currentSecond() + "\n");
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write the hash log", e);
            }
        }

        /** Debugging (SOS-82): at the step, dumps the world's state, reloads this copy's game, and dumps it again. */
        private void dumpReload() {
            if (dumpAtStep >= 0 && Engine.active()) {
                long step = dumpAtStep;
                dumpAtStep = -1;
                Engine.debugAt(step, () -> StateDump.write(dir.resolve(tag + "-at" + step + ".txt")));
            }
            if (dumpReloading && !Engine.viewLoading()) {
                dumpReloading = false;
                event("dumped", "\"step\":" + Engine.step() + ",\"loadMs\":" + Math.round(Engine.lastViewLoadMs()));
                return;
            }
            if (dumpReloadStep < 0 || !Engine.active() || Engine.step() < dumpReloadStep || Engine.viewLoading()) {
                return;
            }
            dumpReloadStep = -1;
            if (dumpRestore.length > 0) {
                dumpSnapshot = StateDump.snapshot();
            } else {
                StateDump.write(dir.resolve(tag + "-before.txt"));
            }
            long at = Engine.step();
            Engine.reloadOwnForDebug(() -> {
                // the load is set and no step has run since: the dump, or the values from before written back
                if (dumpSnapshot != null) {
                    String report = "at step " + Engine.step() + " (reloaded at " + at + ")\n"
                            + StateDump.restore(dumpSnapshot, dumpRestore);
                    dumpSnapshot = null;
                    try {
                        Files.write(dir.resolve(tag + "-restore.txt"), report.getBytes(StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        throw new IllegalStateException("SOSDET rig: cannot write the restore report", e);
                    }
                } else {
                    StateDump.write(dir.resolve(tag + "-after.txt"));
                }
            });
            dumpReloading = true;
        }

        private void afterFrame() {
            if (resyncLoadStarted != 0) {
                resynced();
            } else if (reloaded && running) {
                battleReturned();
            }
            reloaded = false;
            dumpReload();
            exchangeAiLog();
            exchangeOrders();
            exchangeReports();
            exchangeBattle();
            exchangeView();
            retirements();
            exchangeHashes();
            speedEvents();
            if (traceFrom >= 0 && Engine.active() && Engine.step() >= traceFrom) {
                Engine.traceDraws(traceSteps);
                event("tracing", "\"step\":" + Engine.step());
                traceFrom = -1;
            }
            if (running && resyncStep >= 0 && Engine.step() == resyncStep) {
                saveResync();
            }
            if (running && worldStep >= 0 && Engine.step() == worldStep) {
                worldAtStep();
            }
            if (running && uncarveRemoved && wresyncSaver && !editAsked && Engine.desyncHold() == null
                    && Engine.uncarveDue() >= 0) {
                editAsked = Engine.worldEditHold();
                event("edithold", "\"region\":" + Engine.uncarveDue() + ",\"step\":" + Engine.step());
            }
            if (running && onDesync != null && wresyncStep < 0) {
                desyncHold();
            }
            if (running && wresyncStep >= 0 && Engine.step() == wresyncStep) {
                worldResyncAtStep();
            }
            if (running) {
                timing();
                String answered = prompts == null ? null : prompts.answer();
                if (answered != null) {
                    event("prompt", "\"answer\":\"" + answered + "\",\"step\":" + Engine.step());
                }
                if (inBattleAction != null) {
                    inBattle();
                }
                WorldActions.afterFrame();
                if (city && !showMessages) {
                    // the city's messages (the invasion's, a noble's death...) would pause the game waiting for a human
                    VIEW.inters().messages.hide();
                    if (VIEW.inters().fullScreen.isActivated()) { // an engine notice (SOS-41) would too
                        VIEW.inters().fullScreen.deactivate();
                        event("notice", "\"step\":" + Engine.step());
                    }
                }
                if (vanilla ? gameSeconds >= gameSecondsLeft : Engine.step() >= lastStep) {
                    finish();
                } else if (!vanilla) {
                    flushLog(); // the runner compares the copies while they run
                }
            }
            if (++frames % POLL_EVERY_FRAMES == 0) {
                poll();
            }
        }

        /** The host appends what its AI log wrote; a peer takes in what is new. Between frames, so before the next step. */
        private void exchangeAiLog() {
            if (aiFile == null || !Engine.active()) {
                return;
            }
            try {
                if (aiHost) {
                    Files.write(aiFile, Engine.aiLogOut(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    return;
                }
                byte[] in = readNew(aiFile, aiOffset);
                aiOffset += in.length;
                in = link.pass("ai", in, System.nanoTime());
                if (in.length > 0) {
                    Engine.aiLogIn(in);
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: AI log file " + aiFile, e);
            }
        }

        /** A peer appends its player's new orders; the host takes in what is new from each peer. Between frames. */
        private void exchangeOrders() {
            if (!Engine.active()) {
                return;
            }
            try {
                if (ordersOutFile != null) {
                    byte[] out = Engine.ordersOut();
                    if (out.length > 0) {
                        Files.write(ordersOutFile, out, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    }
                }
                for (int i = 0; i < ordersPeers.size(); i++) {
                    byte[] in = readNew(ordersPeers.get(i), ordersOffsets[i]);
                    ordersOffsets[i] += in.length;
                    in = link.pass("orders" + i, in, System.nanoTime());
                    if (in.length > 0) {
                        Engine.ordersIn(ordersPeerPcs.get(i), in);
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: orders file", e);
            }
        }

        /** Own-city mode: copy 1 appends its new reports; a follower takes in what is new. Between frames. */
        private void exchangeReports() {
            if (!Engine.active()) {
                return;
            }
            try {
                if (reportsOutFile != null) {
                    byte[] out = Engine.reportsOut();
                    if (out.length > 0) {
                        Files.write(reportsOutFile, out, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    }
                }
                for (int i = 0; i < reportsIn.size(); i++) {
                    byte[] in = readNew(reportsIn.get(i), reportsOffsets[i]);
                    reportsOffsets[i] += in.length;
                    in = link.pass("reports" + i, in, System.nanoTime());
                    if (in.length > 0) {
                        Engine.reportsIn(reportsInPcs.get(i), in);
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: report file", e);
            }
        }

        /**
         * Own-city battles (plan 0006): the battle PC writes its battle to its rig folder ({@code battle.save}), then
         * the Engage step to {@code battle.done}; every copy, that one too, loads it once the marker names this battle's
         * step. Fixed names, so the relay mirrors them to a copy on another PC. Between frames.
         */
        /** A human retired since the last frame (SOS-66): the step, and what it still owns, which should be nothing. */
        private void retirements() {
            if (!ownCity || !Engine.active()) {
                return;
            }
            for (int slot : sosdet.game.GameHumans.get().slots()) {
                if (!frozenSeen[slot] && Engine.frozen(slot)) {
                    frozenSeen[slot] = true;
                    Faction f = FACTIONS.getByIndex(slot);
                    event("humanfrozen", String.format(Locale.ROOT, "\"slot\":%d,\"step\":%d,\"regions\":%d,\"armies\":%d,"
                            + "\"active\":%b,\"held\":%d", slot, Engine.step(), f.realm().regions(), f.armies().all().size(),
                            FACTIONS.active().contains(f), sosdet.game.GameHumans.get().frozen().heldFor(slot)));
                    note(sosdet.rig.act.WorldActions.frozenProbe(slot)); // its stances and armies as the freeze left them
                }
                if (!retiredSeen[slot] && Engine.retired(slot)) {
                    retiredSeen[slot] = true;
                    Faction f = FACTIONS.getByIndex(slot);
                    event("humanretired", String.format(Locale.ROOT, "\"slot\":%d,\"step\":%d,\"regions\":%d,\"armies\":%d,"
                            + "\"active\":%b", slot, Engine.step(), f.realm().regions(), f.armies().all().size(),
                            FACTIONS.active().contains(f)));
                }
            }
        }

        private void exchangeBattle() {
            if (!Engine.active() || battleDirs.isEmpty()) {
                return;
            }
            if (battleHold && Engine.battleAhead() >= 0) {
                long ahead = Engine.battleAhead();
                String saved = RigHumans.save(dir.resolve("beforebattle.save"));
                event("battleahead", String.format(Locale.ROOT, "\"step\":%d,\"at\":%d,%s", ahead, Engine.step(), saved));
                Engine.battleGo();
            }
            try {
                byte[] out = Engine.battleOut();
                sosdet.OwnBattle b = Engine.battle();
                if (out != null) {
                    Path dir = battleDirs.get(b.pc);
                    Files.write(dir.resolve("battle.save"), out);
                    Files.write(dir.resolve("battle.done"), Long.toString(b.step).getBytes(StandardCharsets.UTF_8));
                    event("battleout", String.format(Locale.ROOT, "\"step\":%d,\"bytes\":%d", b.step, out.length));
                }
                if (b == null || !b.awaiting() || battleLoadedAt == b.step) {
                    return;
                }
                Path done = battleDirs.get(b.pc).resolve("battle.done");
                if (!Files.exists(done)
                        || !new String(Files.readAllBytes(done), StandardCharsets.UTF_8).trim().equals(Long.toString(b.step))) {
                    return;
                }
                battleLoadedAt = b.step;
                Engine.battleIn(Files.readAllBytes(battleDirs.get(b.pc).resolve("battle.save")));
                event("battlein", String.format(Locale.ROOT, "\"step\":%d,\"human\":%d,\"pc\":%d", b.step, b.human, b.pc));
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: battle file", e);
            }
        }

        /**
         * A city view (SOS-82): the host logs it at its step; the owner's copy writes its city ({@code view.save},
         * then {@code view.done} with the freeze step) and its view hashes ({@code view.hash}) to its rig folder; the
         * viewer's copy loads the city and feeds the hashes. Fixed names, so the relay could mirror them. Between frames.
         */
        private void exchangeView() {
            if (viewViewer < 0 || !Engine.active()) {
                return;
            }
            try {
                sosdet.LocalBattle fight = viewBattleAfter >= 0 ? Engine.localBattle(viewOwner) : null;
                if (fight != null && fight.state() == sosdet.LocalBattle.RUNNING) {
                    viewStep = fight.freeze + viewBattleAfter;
                    viewEndStep = viewBattleEnd < 0 ? -1 : fight.freeze + viewBattleEnd;
                    viewBattleAfter = -1;
                }
                if (viewStep >= 0 && aiHost && Engine.step() >= viewStep) {
                    Engine.viewBegin(viewViewer, viewOwner);
                    event("viewbegin", String.format(Locale.ROOT, "\"step\":%d,\"viewer\":%d,\"owner\":%d",
                            Engine.step(), viewViewer, viewOwner));
                    viewStep = -1;
                    viewJoinStep = viewJoinAfter < 0 ? -1 : Engine.step() + viewJoinAfter;
                }
                if (viewJoinStep >= 0 && aiHost && Engine.step() >= viewJoinStep) {
                    Engine.viewBegin(viewJoiner, viewOwner); // the first viewer loads the owner's save again (SOS-151)
                    event("viewbegin", String.format(Locale.ROOT, "\"step\":%d,\"viewer\":%d,\"owner\":%d",
                            Engine.step(), viewJoiner, viewOwner));
                    viewJoinStep = -1;
                }
                if (viewEndStep >= 0 && aiHost && Engine.step() >= viewEndStep) {
                    Engine.viewEnd(viewViewer);
                    event("viewend", String.format(Locale.ROOT, "\"step\":%d,\"viewer\":%d", Engine.step(), viewViewer));
                    if (viewJoiner >= 0) {
                        Engine.viewEnd(viewJoiner);
                        event("viewend", String.format(Locale.ROOT, "\"step\":%d,\"viewer\":%d", Engine.step(), viewJoiner));
                        viewJoinStep = -1;
                    }
                    viewEndStep = -1;
                }
                Path close = viewDir.resolve("view.close");
                if (aiHost && !viewCloseTaken && Files.exists(close)) {
                    // the viewer's copy hit a limit: the host logs the end, as the mod's host does on VIEW_CLOSE
                    String why = new String(Files.readAllBytes(close), StandardCharsets.UTF_8).trim();
                    if (!why.isEmpty()) {
                        viewCloseTaken = Engine.assault() == null;
                        Files.delete(close);
                        Engine.viewEnd(viewViewer, Integer.parseInt(why));
                        event("viewend", String.format(Locale.ROOT, "\"step\":%d,\"viewer\":%d,\"why\":%s",
                                Engine.step(), viewViewer, why));
                        viewEndStep = -1;
                    }
                }
                int me = sosdet.Hooks.localHuman();
                // in an assault every human but the owner views, each from its own hashes (SOS-92 E)
                int viewer = me == viewJoiner || Engine.assault() != null && me != viewOwner ? me : viewViewer;
                sosdet.View v = Engine.view(viewer);
                if (v == null) {
                    return;
                }
                if (!viewTraced && (me == viewOwner || me == viewViewer)) {
                    if (v.state() == sosdet.View.SCHEDULED && !viewTraceOn) {
                        viewTraceOn = true;
                        Engine.traceDraws(300); // the world's draws on the owner's and the viewer's PC
                    }
                    if (v.frozen() && Engine.step() >= v.freeze + 280) {
                        viewTraced = true;
                        Files.write(dir.resolve(tag + "-viewdraws.txt"), Engine.drawTrace(v.freeze, v.freeze + 280)
                                .getBytes(StandardCharsets.UTF_8));
                        Engine.traceDraws(0);
                    }
                }
                if (v.state() != viewSeen) {
                    viewSeen = v.state();
                    event("viewstate", String.format(Locale.ROOT, "\"step\":%d,\"view\":\"%s\",\"worldLoads\":%d,\"loadMs\":%.0f",
                            Engine.step(), clean(v.toString()), sosdet.Hooks.worldLoads(), Engine.lastViewLoadMs()));
                }
                int local = sosdet.Hooks.localHuman();
                if (local == viewOwner) {
                    long t0 = System.nanoTime();
                    byte[] out = Engine.viewOut();
                    if (out != null) {
                        Files.write(viewDir.resolve("view.save"), out);
                        Files.write(viewDir.resolve("view.done"), Long.toString(Engine.step()).getBytes(StandardCharsets.UTF_8));
                        for (int h = 0; h < 64; h++) { // a new viewer's streams start again; one already here goes on (SOS-151)
                            sosdet.View n = Engine.view(h);
                            if (n != null && n.owner == viewOwner && n.freeze == Engine.step()) {
                                Files.deleteIfExists(viewDir.resolve(viewHashFile(h)));
                                Files.deleteIfExists(viewDir.resolve(viewTapeFile(h)));
                            }
                        }
                        event("viewout", String.format(Locale.ROOT, "\"step\":%d,\"bytes\":%d,\"ms\":%.1f",
                                Engine.step(), out.length, (System.nanoTime() - t0) / 1e6));
                    }
                    writeTape(viewViewer);
                    if (viewJoiner >= 0) {
                        writeTape(viewJoiner);
                    }
                    for (int h = 0; h < 64; h++) {
                        byte[] hashes = Engine.view(h) != null ? Engine.viewHashOut(h) : new byte[0];
                        if (hashes.length > 0) {
                            Files.write(viewDir.resolve(viewHashFile(h)), hashes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                        }
                    }
                    return;
                }
                if (local != viewer) {
                    return;
                }
                if (v.state() == sosdet.View.LOADING && Engine.step() == v.freeze) {
                    Path done = viewDir.resolve("view.done");
                    if (Files.exists(done) && new String(Files.readAllBytes(done), StandardCharsets.UTF_8).trim()
                            .equals(Long.toString(v.freeze))) {
                        byte[] city = Files.readAllBytes(viewDir.resolve("view.save"));
                        Engine.viewIn(city);
                        viewTapeOffset = 0;
                        viewHashOffset = 0; // the owner starts a new view.hash for each view (SOS-92: two views in one run)
                        viewCloseSent = false;
                        viewDesyncReported = false;
                        viewCaughtUpSeen = -1;
                        event("viewin", String.format(Locale.ROOT, "\"step\":%d,\"bytes\":%d", Engine.step(), city.length));
                    }
                    return;
                }
                if (Engine.viewRejoinDue()) { // another viewer joined: the owner's save from there, again (SOS-151)
                    Path done = viewDir.resolve("view.done");
                    if (Files.exists(done) && new String(Files.readAllBytes(done), StandardCharsets.UTF_8).trim()
                            .equals(Long.toString(v.rejoinAt()))) {
                        byte[] city = Files.readAllBytes(viewDir.resolve("view.save"));
                        Engine.viewRejoin(city);
                        event("viewrejoin", String.format(Locale.ROOT, "\"step\":%d,\"bytes\":%d", Engine.step(), city.length));
                    }
                    return;
                }
                if (v.state() != sosdet.View.RUNNING) {
                    return;
                }
                if (viewStallStep >= 0 && Engine.step() >= viewStallStep && Engine.viewing() != null) {
                    viewStallStep = -1;
                    event("viewstall", String.format(Locale.ROOT, "\"step\":%d,\"ms\":%d", Engine.step(), viewStallMs));
                    try {
                        Thread.sleep(viewStallMs); // a slow frame: this copy falls behind the host (the keep-up limit)
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("SOSDET rig: the view stall was interrupted", e);
                    }
                }
                int limit = Engine.viewLimit();
                if (limit != sosdet.View.OPEN && !viewCloseSent) {
                    viewCloseSent = true;
                    event("viewlimit", String.format(Locale.ROOT, "\"step\":%d,\"why\":%d,\"behind\":%d",
                            Engine.step(), limit, Engine.behindHost()));
                    if (aiHost) {
                        Engine.viewEnd(viewer == viewJoiner ? viewJoiner : viewViewer, limit);
                    } else if (viewer != viewJoiner) { // the joiner's copy only reports it (SOS-151)
                        Files.write(viewDir.resolve("view.close"), Integer.toString(limit).getBytes(StandardCharsets.UTF_8));
                    }
                }
                if (Engine.viewCaughtUpSeconds() >= 0 && viewCaughtUpSeen < 0) {
                    viewCaughtUpSeen = Engine.viewCaughtUpSeconds();
                    event("viewcaughtup", String.format(Locale.ROOT, "\"step\":%d,\"s\":%.1f", Engine.step(),
                            viewCaughtUpSeen));
                }
                byte[] tape = readNew(viewDir.resolve(viewTapeFile(viewer)), viewTapeOffset);
                for (int at = 0; at + 4 <= tape.length; ) {
                    int length = java.nio.ByteBuffer.wrap(tape, at, 4).getInt();
                    if (at + 4 + length > tape.length) {
                        break; // the rest of this piece isn't written yet
                    }
                    Engine.viewTapeIn(Arrays.copyOfRange(tape, at + 4, at + 4 + length));
                    at += 4 + length;
                    viewTapeOffset += 4 + length;
                }
                byte[] in = readNew(viewDir.resolve(viewHashFile(viewer)), viewHashOffset);
                viewHashOffset += in.length;
                if (in.length > 0) {
                    Engine.viewHashIn(in);
                }
                Desync d = Engine.viewDesync();
                if (d != null && !viewDesyncReported) {
                    viewDesyncReported = true;
                    StringBuilder sections = new StringBuilder();
                    for (String name : d.sections()) {
                        sections.append(sections.length() == 0 ? "\"" : ",\"").append(name).append('"');
                    }
                    event("viewdesync", String.format(Locale.ROOT, "\"step\":%d,\"at\":%d,\"sections\":[%s]", d.step,
                            Engine.step(), sections));
                    if (Engine.assault() != null) { // an assault's lost view reopens (SOS-92 G)
                        if (aiHost) {
                            Engine.viewEnd(viewViewer, sosdet.View.DESYNC);
                        } else {
                            Files.write(viewDir.resolve("view.close"), Integer.toString(sosdet.View.DESYNC).getBytes(StandardCharsets.UTF_8));
                        }
                    }
                }
                if (Engine.step() >= viewNextStatus) {
                    viewNextStatus = Engine.step() + 150;
                    event("viewstatus", String.format(Locale.ROOT, "\"step\":%d,\"compared\":%d,\"behind\":%d",
                            Engine.step(), Engine.viewHashesCompared(), Engine.behindHost()));
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: view file", e);
            } catch (RuntimeException e) {
                java.io.StringWriter w = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(w));
                event("viewerror", "\"trace\":\"" + clean(w.toString()) + "\""); // the test's view of a crash
                throw e;
            }
        }

        /** The owner's hashes for this viewer: the rig's view, or the other viewer of an assault with three humans. */
        private String viewHashFile(int viewer) {
            return viewer == viewViewer ? "view.hash" : "view.hash2";
        }

        /** The battle's tape for this watcher: the rig's view's, or the second viewer's (SOS-151). */
        private String viewTapeFile(int viewer) {
            return viewer == viewJoiner ? "view.tape2" : "view.tape";
        }

        /** The owner's copy: its tape for the watcher in {@code viewer} since the last call, each piece with its length. */
        private void writeTape(int viewer) throws IOException {
            byte[] tape = Engine.viewTapeOut(viewer);
            if (tape.length > 0) { // the watcher takes whole pieces
                Files.write(viewDir.resolve(viewTapeFile(viewer)), java.nio.ByteBuffer.allocate(4 + tape.length)
                        .putInt(tape.length).put(tape).array(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        }

        /** The per-step log's hash: the city, or in own-city mode the world only (each copy's city is its own). */
        private long stateHash() {
            if (!city) {
                return battleHash();
            }
            return ownCity ? GameHash.worldHash() : cityHash();
        }

        /** This copy's new hashes go to its file; the other copies' new hashes go to the engine. Between frames. */
        private void exchangeHashes() {
            if (hashFile == null || !Engine.active()) {
                return;
            }
            try {
                byte[] out = Engine.hashOut();
                if (out.length > 0) {
                    Files.write(hashFile, out, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                for (int i = 0; i < hashPeers.size(); i++) {
                    byte[] in = readNew(hashPeers.get(i), hashOffsets[i]);
                    hashOffsets[i] += in.length;
                    in = link.pass("hashes" + i, in, System.nanoTime());
                    if (in.length > 0) {
                        Engine.hashIn(hashPeerPcs.get(i), in);
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: hash file", e);
            }
            Desync d = Engine.desync();
            if (d != null && !desyncReported) {
                desyncReported = true;
                try {
                    Files.write(dir.resolve(desyncFile()), Engine.desyncReport().getBytes(StandardCharsets.UTF_8));
                    // with the draw trace on: the draws from the hash before the desync up to it
                    Files.write(dir.resolve(tag + "-draws.txt"), Engine.drawTrace(d.step - 60, d.step + 1)
                            .getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new IllegalStateException("SOSDET rig: cannot write the desync report", e);
                }
                StringBuilder sections = new StringBuilder();
                for (String name : d.sections()) {
                    sections.append(sections.length() == 0 ? "\"" : ",\"").append(name).append('"');
                }
                String cityPart = Engine.desyncCityPart();
                event("desync", String.format(Locale.ROOT, "\"step\":%d,\"pc\":%d,\"noticedAt\":%d,\"sections\":[%s],\"divisions\":%s,"
                        + "\"resyncs\":%d,\"cityStep\":%d,\"cityPart\":\"%s\"", d.step, d.pc, d.noticedAt, sections,
                        Arrays.toString(d.divisions()), resyncs, d.cityStep(), cityPart == null ? "" : clean(cityPart)));
            }
            String detail = d == null || detailReported ? null : Engine.desyncDetail();
            if (detail != null) {
                detailReported = true; // the other copy's values came with its hashes (N9): the report again, with them
                try {
                    Files.write(dir.resolve(desyncFile()), Engine.desyncReport().getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new IllegalStateException("SOSDET rig: cannot write the desync report", e);
                }
                StringBuilder parts = new StringBuilder();
                for (String name : d.reportParts()) {
                    parts.append(parts.length() == 0 ? "\"" : ",\"").append(name).append('"');
                }
                String first = detail.lines().findFirst().orElse("").trim();
                event("desyncdetail", String.format(Locale.ROOT, "\"step\":%d,\"pc\":%d,\"parts\":[%s],\"first\":\"%s\"",
                        d.step, d.pc, parts, clean(first)));
            }
        }

        /** This copy's desync report: the first run's, then one per resync ({@code -r1}, ...). */
        private String desyncFile() {
            return tag + "-desync" + (resyncs == 0 ? "" : "-r" + resyncs) + ".txt";
        }

        /** What a file has past {@code offset} (a record still being written waits in the engine). */
        private void reportsIn(String[] c) {
            reportsInPcs.add(Integer.parseInt(c[1]));
            reportsIn.add(Paths.get(rest(Arrays.copyOfRange(c, 1, c.length))));
            reportsOffsets = Arrays.copyOf(reportsOffsets, reportsIn.size());
        }

        private static byte[] readNew(Path file, long offset) throws IOException {
            if (!Files.exists(file)) {
                return new byte[0];
            }
            try (java.nio.channels.SeekableByteChannel ch = Files.newByteChannel(file)) {
                long size = ch.size();
                if (size <= offset) {
                    return new byte[0];
                }
                java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate((int) (size - offset));
                ch.position(offset);
                while (b.hasRemaining() && ch.read(b) > 0) {
                    // read what is there now
                }
                return Arrays.copyOf(b.array(), b.position());
            }
        }

        /**
         * Forced desync (SOS-29): the first soldier in a division gets the most injuries there are, so the game kills them
         * on their next update. A lasting change (a speed nudge healed within 30 steps in the city run NC29).
         */
        private void nudge() {
            ENTITY[] all = SETT.ENTITIES().getAllEnts();
            int max = Math.min(all.length, SETT.ENTITIES().Imax() + 1);
            for (int i = 0; i < max; i++) {
                ENTITY e = all[i];
                if (e instanceof Humanoid && !e.isRemoved() && ((Humanoid) e).division() != null) {
                    Humanoid h = (Humanoid) e;
                    STATS.NEEDS().INJURIES.COUNT.indu().set(h.indu(), STATS.NEEDS().INJURIES.COUNT.indu().max(h.indu()));
                    event("nudged", String.format(Locale.ROOT, "\"step\":%d,\"entity\":%d,\"division\":%d", Engine.step(), i,
                            ((Humanoid) e).division().index()));
                    return;
                }
            }
            event("error", "\"message\":\"nudge: no soldier\"");
        }

        /** The city section's parts at this step, as the engine hashes them: bytes, times and hashes, one line each. */
        private void cityParts(long step) {
            if (cityProbe == null) {
                cityProbe = new sosdet.game.GameCity();
            }
            String text;
            try {
                text = cityProbe.probe();
            } catch (RuntimeException | LinkageError e) { // the probe's one boundary: its failure is the run's finding
                java.io.StringWriter w = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(w));
                text = w.toString();
            }
            try {
                Files.write(dir.resolve(tag + "-cityparts-" + step + ".txt"), text.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write the city parts", e);
            }
            event("citypartsdone", "\"step\":" + step);
        }

        private sosdet.game.GameCity cityProbe;

        /** One city part's save data at this step, as the engine hashes it, for comparing two copies byte by byte. */
        private void cityDump(long step) {
            if (cityProbe == null) {
                cityProbe = new sosdet.game.GameCity();
            }
            byte[] bytes = cityProbe.dump(cityDumpName);
            if (bytes == null) {
                event("error", "\"message\":\"citydump: no city part " + clean(cityDumpName) + "\"");
                return;
            }
            try {
                Files.write(dir.resolve(tag + "-citydump-" + step + ".bin"), bytes);
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write the city dump", e);
            }
            event("citydumped", "\"step\":" + step + ",\"bytes\":" + bytes.length);
        }

        /** Host: saves the resync at the current step (between steps), then loads it like every peer. */
        private void saveResync() {
            long t0 = System.nanoTime();
            long step = Engine.step();
            byte[] state = Engine.resyncSave(resyncSave);
            long saved = System.nanoTime();
            try {
                Files.write(resyncState, state);
                event("resyncsaved", String.format(Locale.ROOT, "\"step\":%d,\"saveMs\":%.0f,\"saveBytes\":%d,\"stateBytes\":%d",
                        step, (saved - t0) / 1e6, Files.size(resyncSave), state.length));
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write " + resyncState, e);
            }
            resyncStep = -1;
            loadResync(resyncSave, state);
        }

        /** Loads a resync (every copy, the host included); the run goes on from its step once loaded. */
        private void loadResync(Path save, byte[] state) {
            resyncLoadStarted = System.nanoTime();
            event("resyncloading", "\"fromStep\":" + Engine.step());
            Engine.resyncLoad(save, state, () -> {
                if (!city) {
                    BattleState.setLoaded(exiter(), save, false);
                }
            });
            // a desync after the resync is reported too, in its own file (K1: whether a resync holds)
            desyncReported = false;
            detailReported = false;
            resyncs++;
        }

        /**
         * Held at the world step: copy 1 saves the whole game and runs on; a loading copy waits for that save, loads
         * only the world's sections from it into the running game (SOS-38 spike), and runs on.
         */
        private void worldAtStep() {
            Path done = Paths.get(worldFile + ".done");
            long t0 = System.nanoTime();
            if (worldSaver) {
                GameResync.save(worldFile);
                try {
                    Files.write(done, new byte[0]);
                } catch (IOException e) {
                    throw new IllegalStateException("SOSDET rig: cannot write " + done, e);
                }
                event("worldsaved", String.format(Locale.ROOT, "\"step\":%d,\"saveMs\":%.0f,\"saveBytes\":%d", Engine.step(),
                        (System.nanoTime() - t0) / 1e6, worldFile.toFile().length()));
                if (worldSelfLoad) {
                    long t1 = System.nanoTime();
                    String loaded = loadWorld();
                    event("worldloaded", String.format(Locale.ROOT, "\"step\":%d,\"loadMs\":%.0f,\"sections\":%s",
                            Engine.step(), (System.nanoTime() - t1) / 1e6, loaded));
                }
            } else {
                if (!Files.exists(done)) {
                    return; // copy 1 hasn't saved yet: stay held
                }
                String loaded = loadWorld();
                event("worldloaded", String.format(Locale.ROOT, "\"step\":%d,\"loadMs\":%.0f,\"sections\":%s", Engine.step(),
                        (System.nanoTime() - t0) / 1e6, loaded));
            }
            worldStep = -1;
            runOn();
        }

        /**
         * The world resync (SOS-38): copy 1 saves the game and the engine's world state, then loads only the world
         * from it; every other copy holds at the step until copy 1 has saved, then does the same load.
         */
        private void worldResyncAtStep() {
            Path done = Paths.get(wresyncState + ".done");
            long t0 = System.nanoTime();
            byte[] state;
            try {
                if (wresyncSaver) {
                    carving();
                    state = Engine.battle() != null ? Engine.battleResyncSave(wresyncSave) : Engine.worldResyncSave(wresyncSave);
                    Files.write(wresyncState, state);
                    Files.write(done, Long.toString(Engine.step()).getBytes(StandardCharsets.US_ASCII));
                    event("worldresyncsaved", String.format(Locale.ROOT, "\"step\":%d,\"saveMs\":%.0f,\"saveBytes\":%d",
                            Engine.step(), (System.nanoTime() - t0) / 1e6, wresyncSave.toFile().length()));
                    t0 = System.nanoTime();
                } else {
                    if (!Files.exists(done)
                            || !new String(Files.readAllBytes(done), StandardCharsets.US_ASCII).equals(Long.toString(Engine.step()))) {
                        return; // copy 1 hasn't saved this one yet: stay held
                    }
                    state = Files.readAllBytes(wresyncState);
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: world resync files " + wresyncState, e);
            }
            if (Engine.battle() != null) {
                Engine.battleResyncLoad(wresyncSave, state);
            } else {
                Engine.worldResyncLoad(wresyncSave, state);
            }
            event("worldresynced", String.format(Locale.ROOT, "\"step\":%d,\"loadMs\":%.0f", Engine.step(),
                    (System.nanoTime() - t0) / 1e6));
            if (carveEachSpec != null) { // every copy, on the world they all loaded: is a carve the same on every PC?
                carveSpec = carveEachSpec;
                carveEachSpec = null;
                carving();
                event("carvedlayout", String.format(Locale.ROOT, "\"step\":%d,\"layout\":\"%016x\"", Engine.step(),
                        sosdet.game.GameCarve.layoutDigest()));
            }
            if (wresyncSaveGame != null) {
                event("savegame", RigHumans.save(dir.resolve(wresyncSaveGame)));
                wresyncSaveGame = null;
                if (rejoinOut) { // the host's rejoin files for the saves just made, as the mod's restart (SOS-193)
                    byte[] rejoin = Engine.rejoinOut(dir.resolve("rejoin-world.save"));
                    try {
                        Files.write(dir.resolve("rejoin.state"), rejoin);
                    } catch (IOException e) {
                        throw new IllegalStateException("SOSDET rig: cannot write the rejoin state", e);
                    }
                    event("rejoinout", "\"step\":" + Engine.step() + ",\"bytes\":" + rejoin.length);
                    rejoinOut = false;
                }
            }
            wresyncStep = -1;
            if (wresyncNext >= 0) {
                wresyncStep = wresyncNext;
                wresyncNext = -1;
                limit(Math.min(lastStep, wresyncStep)); // held there for the second world resync
                return;
            }
            runOn();
        }

        /** Copy 1, before it saves a world resync: the carve or un-carve asked for (SOS-184), each once. */
        private void carving() {
            if (carveSpec != null) {
                String spec = carveSpec;
                carveSpec = null;
                long t0 = System.nanoTime();
                String done = sosdet.rig.act.WorldActions.carve(spec);
                event("carved", String.format(Locale.ROOT, "\"step\":%d,\"ms\":%.0f,\"text\":\"%s\"", Engine.step(),
                        (System.nanoTime() - t0) / 1e6, Instance.clean(done)));
            } else if (uncarveNext) {
                uncarveNext = false;
                String done = sosdet.rig.act.WorldActions.uncarve();
                event("uncarved", "\"step\":" + Engine.step() + ",\"text\":\"" + Instance.clean(done) + "\"");
            } else if (uncarveRemoved && seenHold != null && seenHold.edit()) {
                int region = Engine.uncarveDue();
                if (region >= 0) {
                    Engine.uncarve(region);
                }
                editAsked = false;
                event("uncarved", String.format(Locale.ROOT, "\"step\":%d,\"text\":\"removed human's region %d; layout %016x\"",
                        Engine.step(), region, sosdet.game.GameCarve.layoutDigest()));
            }
        }

        /**
         * The desync flow (SOS-53), as the mod's window would run it with the host's choice made in advance: at the
         * engine's hold step, "resync" makes it a world resync there (copy 1 saves, every copy loads); "exit" saves this
         * PC's game and ends the run.
         */
        private void desyncHold() {
            sosdet.DesyncHold h = Engine.desyncHold();
            if (h == null || h == seenHold || Engine.step() != h.holdStep) {
                return;
            }
            seenHold = h;
            event("desynchold", String.format(Locale.ROOT, "\"desyncStep\":%d,\"pc\":%d,\"holdStep\":%d", h.desyncStep, h.pc,
                    h.holdStep));
            if (onDesync.equals("resync")) {
                wresyncStep = h.holdStep;
                return;
            }
            event("desyncexit", RigHumans.save(dir.resolve("desync-exit.save")));
            finish();
        }

        /** Loads the sections named in worldKeys from worldFile into the running game, as GameSaver.load reads them. */
        private String loadWorld() {
            StringBuilder loaded = new StringBuilder("{");
            try {
                Field smapField = GameSaver.class.getDeclaredField("smap");
                smapField.setAccessible(true);
                @SuppressWarnings("unchecked") // GameSaver.smap is a KeyMap<Savable>
                KeyMap<Savable> smap = (KeyMap<Savable>) smapField.get(GAME.saver());
                Method load = Savable.class.getDeclaredMethod("load", FileGetter.class);
                load.setAccessible(true);
                FileGetter f = new FileGetter(worldFile, true);
                int spec = f.i();
                f.setPosition(f.getPosition() + spec); // GameSpec
                for (int list = 0; list < 2; list++) { // GameSaver's "before" list, then "all"
                    int am = f.i();
                    for (int i = 0; i < am; i++) {
                        String k = f.chars();
                        int le = f.i();
                        int end = f.getPosition() + le;
                        if (worldKeys.contains(k)) {
                            Savable s = smap.get(k);
                            if (s == null) {
                                throw new IllegalStateException("SOSDET rig: no section " + k + " in this game");
                            }
                            long t = System.nanoTime();
                            load.invoke(s, f);
                            if (f.getPosition() != end) {
                                throw new IllegalStateException("SOSDET rig: section " + k + " read " + (f.getPosition() - end + le)
                                        + " of " + le + " bytes");
                            }
                            loaded.append(loaded.length() == 1 ? "" : ",").append(String.format(Locale.ROOT,
                                    "\"%s\":{\"bytes\":%d,\"ms\":%.0f}", k, le, (System.nanoTime() - t) / 1e6));
                        } else {
                            f.setPosition(end);
                        }
                    }
                }
            } catch (IOException | ReflectiveOperationException e) {
                throw new IllegalStateException("SOSDET rig: world load from " + worldFile + " failed", e);
            }
            return loaded.append('}').toString();
        }

        /** The first frame of the game loaded at a map battle's end (SOS-32): the run goes on at the same step. */
        private void battleReturned() {
            GAME.SPEED.speedSet(speed);
            runOn(); // a battle's resync loads here too, and holds at its step
            event("battlereturned", "\"step\":" + Engine.step() + ",\"messages\":" + Engine.localMessagesBack());
        }

        /** Peer: the first frame of the game loaded for a resync. */
        private void resynced() {
            double seconds = (System.nanoTime() - resyncLoadStarted) / 1e9;
            resyncLoadStarted = 0;
            if (!city) {
                try {
                    hideDeployPanel();
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("SOSDET rig: cannot hide the deploy panel", e);
                }
            }
            GAME.SPEED.speedSet(speed);
            try {
                // lines before this for later steps came from the game before the load; the runner drops them
                log.write("resync," + Engine.step() + ",0\n");
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write the hash log", e);
            }
            runOn();
            event("resynced", String.format(Locale.ROOT, "\"step\":%d,\"loadSeconds\":%.1f", Engine.step(), seconds));
        }

        /**
         * A rejoin (SOS-193), as the mod's restart does: this copy loaded its own save (the returning copy its freeze save);
         * the world of the host's world resync save goes in, with its state and no human retired since, then the slot
         * thaws, before step 1.
         */
        private void rejoin() throws IOException {
            byte[] state = Files.readAllBytes(rejoinState);
            Path copy = dir.resolve("rejoin-world.save");
            Files.copy(rejoinWorld, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            long t0 = System.nanoTime();
            Engine.rejoinLoad(copy, state);
            int held = sosdet.game.GameHumans.get().frozen().heldFor(rejoinSlot);
            Engine.thawHuman(rejoinSlot);
            event("rejoined", String.format(Locale.ROOT, "\"slot\":%d,\"step\":%d,\"held\":%d,\"ms\":%.0f,\"frozen\":%b",
                    rejoinSlot, Engine.step(), held, (System.nanoTime() - t0) / 1e6, Engine.frozen(rejoinSlot)));
            note("after the rejoin, " + sosdet.rig.act.WorldActions.frozenProbe(rejoinSlot));
            rejoinWorld = null;
        }

        /** Lets the run go on to its last step, or freely. */
        private void runOn() {
            limit(lastStep);
        }

        /** The run may reach this step ({@code Long.MAX_VALUE}: no last step); the engine's pacing caps it too. */
        private void limit(long last) {
            if (last == Long.MAX_VALUE) {
                Engine.runFreely();
            } else {
                Engine.runUntil(last);
            }
        }

        /** The speed line as it changes, and the agreed speed once a second, as events (SOS-42). */
        private void speedEvents() {
            if (vanilla || !Engine.active()) {
                return;
            }
            String notice = Engine.speedNotice();
            if (notice != null && !notice.equals(speedNoticeSeen)) {
                event("speednotice", "\"text\":\"" + clean(notice) + "\",\"step\":" + Engine.step());
            }
            speedNoticeSeen = notice;
            long now = System.nanoTime();
            if (now - speedLookedAt < 1_000_000_000L) {
                return;
            }
            speedLookedAt = now;
            long watched = Engine.watchedDropped();
            if (watched != watchedSeen) {
                watchedSeen = watched;
                event("watched", "\"dropped\":" + watched + ",\"step\":" + Engine.step());
            }
            long notCommanded = Engine.ordersNotCommanded();
            if (notCommanded != notCommandedSeen) {
                notCommandedSeen = notCommanded;
                event("notcommanded", "\"skipped\":" + notCommanded + ",\"step\":" + Engine.step());
            }
            sosdet.BattleOutcome outcome = Engine.battleOutcomeTake();
            if (outcome != null) { // SOS-83: a battle between two humans ended
                event("outcome", "\"winner\":" + outcome.winner + ",\"loser\":" + outcome.loser + ",\"retreat\":"
                        + outcome.retreat + ",\"winnerLosses\":" + outcome.winnerLosses + ",\"loserLosses\":"
                        + outcome.loserLosses + ",\"step\":" + outcome.step);
            }
            double agreed = Engine.stats().agreedSpeed;
            if (agreed != speedSeen) {
                speedSeen = agreed;
                event("agreedspeed", String.format(Locale.ROOT, "\"agreed\":%.3f,\"step\":%d", agreed, Engine.step()));
            }
        }

        /** One line per frame: the previous frame's update time (patch 91) and the game time it advanced. */
        private void timing() {
            try {
                if (pendingGameSeconds >= 0) {
                    timing.write(Engine.lastFrameUpdateNanos() + "," + pendingGameSeconds + "\n");
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write the timing log", e);
            }
            pendingGameSeconds = frameGameSeconds;
            frameGameSeconds = 0;
        }

        /**
         * Records the simulation thread's stack once for every step that runs over 100 ms; with {@code stallprofile},
         * every 50 ms while it runs, so the samples show where a long step's time goes.
         */
        private void startStallSampler(Path file) {
            sampling = true;
            Thread t = new Thread(() -> {
                long sampled = 0;
                long sampledAt = 0;
                while (sampling) {
                    long start = Engine.stepStartNanos();
                    Thread sim = simThread;
                    long now = System.nanoTime();
                    boolean again = stallProfile && start == sampled && now - sampledAt >= STALL_SAMPLE_MILLIS * 1_000_000;
                    if (start != 0 && (start != sampled || again) && sim != null && now - start > STALL_NANOS) {
                        sampled = start;
                        sampledAt = now;
                        StringBuilder sb = new StringBuilder("step over 100 ms, at step " + safeStep() + ", "
                                + (now - start) / 1_000_000 + " ms in:\n");
                        for (StackTraceElement e : sim.getStackTrace()) {
                            sb.append("  at ").append(e).append('\n');
                        }
                        try {
                            Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
                                    StandardOpenOption.APPEND);
                        } catch (IOException e) {
                            return; // diagnostics only; the run itself goes on
                        }
                    }
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "sosdet-rig-stall-sampler");
            t.setDaemon(true);
            t.start();
        }

        private static long safeStep() {
            return Engine.active() ? Engine.step() : -1;
        }

        /** The rig's only boundary for failures: a failed command is reported and the copy keeps running. */
        private void poll() {
            if (!Files.exists(commandFile)) {
                return;
            }
            String command;
            try {
                command = new String(Files.readAllBytes(commandFile), StandardCharsets.UTF_8).trim();
                Files.delete(commandFile);
            } catch (IOException e) {
                return; // the runner is still writing it (Windows locks the file meanwhile): read it next poll
            }
            if (command.isEmpty()) {
                return;
            }
            try {
                execute(command.split("\\s+"));
            } catch (RuntimeException | ReflectiveOperationException | IOException e) {
                e.printStackTrace(System.out); // the game log keeps where it came from
                event("error", "\"command\":\"" + clean(command) + "\",\"message\":\"" + clean(e.toString()) + "\"");
            }
        }

        private void execute(String[] c) throws ReflectiveOperationException, IOException {
            switch (c[0]) {
            case "begin":
                if (Engine.active()) {
                    Engine.end();
                }
                Engine.begin();
                event("begin", "");
                return;
            case "end":
                Engine.end();
                event("end", "");
                return;
            case "loadseed":
                Engine.armLoadSeed(Integer.parseInt(c[1]));
                event("loadseed", "\"seed\":" + Integer.parseInt(c[1]));
                return;
            case "holdworld":
                Engine.holdWorld(c[1].equals("1"));
                event("holdworld", "\"held\":" + c[1].equals("1"));
                return;
            case "load":
                event("loading", "\"save\":\"" + clean(rest(c)) + "\"");
                new GameLoader(PATHS.local().save().get(rest(c))).set();
                return;
            case "generate":
                generate(Integer.parseInt(c[1]), Integer.parseInt(c[2]), c.length > 3 ? Integer.parseInt(c[3]) : 0);
                return;
            case "loadbattle":
                loadBattle(rest(c));
                return;
            case "stallprofile":
                stallProfile = true;
                event("stallprofile", "\"every\":" + STALL_SAMPLE_MILLIS);
                return;
            case "tracedraws":
                traceSteps = Integer.parseInt(c[1]);
                traceFrom = c.length > 2 ? Long.parseLong(c[2]) : -1;
                if (traceFrom < 0) {
                    Engine.traceDraws(traceSteps);
                }
                event("tracedraws", "\"steps\":" + c[1] + ",\"from\":" + traceFrom);
                return;
            case "speed":
                Engine.speed(Double.parseDouble(c[1]));
                event("speed", "\"agreed\":" + c[1]);
                return;
            case "seed":
                Engine.seed(Integer.parseInt(c[1]));
                event("seeded", "\"seed\":" + Integer.parseInt(c[1]));
                return;
            case "invade":
                invadeMen = Integer.parseInt(c[1]);
                event("invade", "\"men\":" + invadeMen);
                return;
            case "ai":
                if (c[1].equals("instep")) {
                    Engine.aiInStep();
                } else if (c[1].equals("host")) {
                    Engine.aiHost(Long.parseLong(c[2], 16));
                } else if (c[1].equals("peer")) {
                    Engine.aiPeer(Long.parseLong(c[2], 16));
                } else {
                    throw new IllegalArgumentException("SOSDET rig: ai " + c[1]);
                }
                event("ai", "\"mode\":\"" + Engine.aiMode() + "\"");
                return;
            case "pc":
                Engine.localPc(Integer.parseInt(c[1]));
                event("pc", "\"pc\":" + Integer.parseInt(c[1]));
                return;
            case "cmd":
                // a scripted player: the call the game's UI makes, run outside the step where the UI acts (ADR 0002)
                playerAction(Arrays.copyOfRange(c, 1, c.length));
                event("cmd", "\"action\":\"" + clean(rest(c)) + "\"");
                return;
            case "play":
                // a player who may be wrong (an LLM agent): an action that fails is refused, not a failed run
                try {
                    playerAction(Arrays.copyOfRange(c, 1, c.length));
                } catch (RuntimeException e) {
                    event("refused", "\"action\":\"" + clean(rest(c)) + "\",\"message\":\"" + clean(e.toString()) + "\"");
                    return;
                }
                event("played", "\"action\":\"" + clean(rest(c)) + "\",\"step\":" + Engine.step());
                return;
            case "ailog":
                aiHost = c[1].equals("host");
                aiFile = Paths.get(rest(Arrays.copyOfRange(c, 1, c.length)));
                aiOffset = 0;
                event("ailog", "\"host\":" + aiHost + ",\"file\":\"" + clean(aiFile.toString()) + "\"");
                return;
            case "hashes":
                hashFile = Paths.get(rest(c));
                Files.deleteIfExists(hashFile);
                desyncReported = false;
                detailReported = false;
                event("hashes", "\"file\":\"" + clean(hashFile.toString()) + "\"");
                return;
            case "ordersout":
                ordersOutFile = Paths.get(rest(c));
                Files.deleteIfExists(ordersOutFile);
                event("ordersout", "\"file\":\"" + clean(ordersOutFile.toString()) + "\"");
                return;
            case "ordersfrom":
                ordersPeerPcs.add(Integer.parseInt(c[1]));
                ordersPeers.add(Paths.get(rest(Arrays.copyOfRange(c, 1, c.length))));
                ordersOffsets = Arrays.copyOf(ordersOffsets, ordersPeers.size());
                event("ordersfrom", "\"pc\":" + c[1]);
                return;
            case "state":
                event("state", state());
                return;
            case "hashpeer":
                hashPeerPcs.add(Integer.parseInt(c[1]));
                hashPeers.add(Paths.get(rest(Arrays.copyOfRange(c, 1, c.length))));
                hashOffsets = Arrays.copyOf(hashOffsets, hashPeers.size());
                event("hashpeer", "\"pc\":" + c[1]);
                return;
            case "resyncat":
                resyncStep = Long.parseLong(c[1]);
                resyncSave = Paths.get(c[2]);
                resyncState = Paths.get(c[3]);
                event("resyncat", "\"step\":" + resyncStep);
                return;
            case "resyncnow":
                resyncSave = Paths.get(c[1]);
                resyncState = Paths.get(c[2]);
                saveResync();
                return;
            case "resyncload":
                loadResync(Paths.get(c[1]), Files.readAllBytes(Paths.get(c[2])));
                return;
            case "link":
                link.set(Long.parseLong(c[1]), Long.parseLong(c[2]));
                event("link", "\"delayMs\":" + c[1] + ",\"jitterMs\":" + c[2]);
                return;
            case "pace":
                paceLead = Long.parseLong(c[1]);
                int[] pcs = new int[hashPeerPcs.size()];
                for (int i = 0; i < pcs.length; i++) {
                    pcs[i] = hashPeerPcs.get(i);
                }
                Engine.pace(pcs, paceLead);
                event("pace", "\"lead\":" + paceLead);
                return;
            case "commanders":
                commanders(c[1], c[2]);
                return;
            case "watchonly":
                Engine.watchOnly(true);
                event("watchonly", "\"step\":" + Engine.step());
                return;
            case "followspeed":
                Engine.followAgreedSpeed();
                event("followspeed", "\"step\":" + Engine.step());
                return;
            case "owncity":
                Engine.ownCity();
                ownCity = true;
                event("owncity", "");
                return;
            case "battledir":
                battleDirs.put(Integer.parseInt(c[1]), Paths.get(rest(Arrays.copyOfRange(c, 1, c.length))));
                event("battledir", "\"pc\":" + c[1]);
                break;
            case "battlehold": // the hold before a battle (SOS-70): own-city mode first
                Engine.battleHold(true);
                battleHold = true;
                event("battlehold", "");
                return;
            case "reportsout":
                reportsOutFile = Paths.get(rest(c));
                Files.deleteIfExists(reportsOutFile);
                event("reportsout", "\"file\":\"" + clean(reportsOutFile.toString()) + "\"");
                return;
            case "reportsfrom":
                Engine.reportsFrom(Integer.parseInt(c[1]));
                reportsIn(c);
                event("reportsfrom", "\"pc\":" + c[1]);
                return;
            case "reportsin": // reportsin <pc> <file>: another PC's human's reports (SOS-46)
                reportsIn(c);
                event("reportsin", "\"pc\":" + c[1]);
                return;
            case "ondesync": // ondesync <resync|exit> <save|load> <world save> <world state>: the host's choice at a desync hold (SOS-53)
                onDesync = c[1];
                wresyncSaver = c[2].equals("save");
                wresyncSave = Paths.get(c[3]);
                wresyncState = Paths.get(c[4]);
                event("ondesync", "\"choice\":\"" + onDesync + "\"");
                return;
            case "uncarveremoved": // uncarveremoved: the host un-carves a gone human's city-state at an edit hold (SOS-188)
                uncarveRemoved = true;
                event("uncarveremoved", "\"on\":true");
                return;
            case "joinslot": // the slot a new human would take (hot-join, SOS-189)
                event("joinslot", "\"slot\":" + Engine.joinSlot());
                return;
            case "addhuman": { // addhuman X Y SAVE: no session; a new human carved at X,Y, then the game saved as SAVE (SOS-189)
                int slot = Engine.joinSlot();
                // the saves folder's path for a new file: PATHS' get() finds existing saves only
                Path file = PATHS.local().save().get("sosdet-city").resolveSibling(c[3] + ".save");
                long t0 = System.nanoTime();
                String done = Engine.addHuman(new sosdet.HumanStart(FACTIONS.player().race().key, "Newcomer", null,
                        Integer.parseInt(c[1]), Integer.parseInt(c[2])), FACTIONS.player().credits().getD());
                event("addhuman", String.format(Locale.ROOT, "\"slot\":%d,\"ms\":%.0f,\"text\":\"%s\",%s", slot,
                        (System.nanoTime() - t0) / 1e6, clean(done), RigHumans.save(file)));
                return;
            }
            case "carveeach": // carveeach SPEC: every copy carves a city-state right after its next world resync load
                carveEachSpec = c[1];
                event("carveeach", "\"spec\":\"" + carveEachSpec + "\"");
                return;
            case "carveat": // carveat SPEC: copy 1 carves a city-state just before its next world resync save (SOS-184)
                carveSpec = c[1];
                event("carveat", "\"spec\":\"" + carveSpec + "\"");
                return;
            case "wresyncsavegame": // wresyncsavegame FILE: save the game to the run folder right after the next world resync load (SOS-184)
                wresyncSaveGame = c[1];
                event("wresyncsavegame", "\"file\":\"" + clean(c[1]) + "\"");
                return;
            case "worldresyncnext": // worldresyncnext STEP [uncarve]: a second world resync once the first is done (SOS-184)
                wresyncNext = Long.parseLong(c[1]);
                uncarveNext = c.length > 2 && c[2].equals("uncarve");
                event("worldresyncnext", "\"step\":" + wresyncNext);
                return;
            case "worldresyncat":
                wresyncStep = Long.parseLong(c[1]);
                wresyncSaver = c[2].equals("save");
                wresyncSave = Paths.get(c[3]);
                wresyncState = Paths.get(c[4]);
                event("worldresyncat", "\"step\":" + wresyncStep);
                return;
            case "worldat":
                worldStep = Long.parseLong(c[1]);
                worldSaver = c[2].startsWith("save");
                worldSelfLoad = c[2].equals("saveload");
                worldFile = Paths.get(c[3]);
                worldKeys = Arrays.asList(c[4].split(","));
                event("worldat", "\"step\":" + worldStep);
                return;
            case "inbattle":
                inBattleAfter = Long.parseLong(c[1]);
                inBattleAction = Arrays.copyOfRange(c, 2, c.length);
                inBattleFrom = -1;
                event("inbattlearmed", "\"after\":" + inBattleAfter);
                return;
            case "showmessages":
                showMessages = true;
                event("showmessages", "");
                return;
            case "answerprompts": // answerprompts [engage <retreat after steps> [restart <steps>]] | answerprompts wait
                boolean waitOut = c.length > 1 && c[1].equals("wait");
                prompts = new PromptAnswers(c.length > 2 && c[1].equals("engage"), c.length > 2 ? Long.parseLong(c[2]) : 0,
                        c.length > 4 && c[3].equals("restart") ? Long.parseLong(c[4]) : 0, waitOut);
                event("answerprompts", "");
                return;
            case "nudge":
                nudgeStep = Long.parseLong(c[1]);
                event("nudge", "\"step\":" + nudgeStep);
                return;
            case "citynudge":
                cityNudgeStep = Long.parseLong(c[1]);
                event("citynudge", "\"step\":" + cityNudgeStep);
                return;
            case "citydump":
                cityDumpStep = Long.parseLong(c[1]);
                cityDumpName = c[2].replace('_', ' ');
                event("citydump", "\"step\":" + cityDumpStep);
                return;
            case "cityparts":
                cityPartsSteps.add(Long.parseLong(c[1]));
                event("cityparts", "\"step\":" + c[1]);
                return;
            case "run":
                run(c[1].equals("city"), Long.parseLong(c[2]), Double.parseDouble(c[3]), c[4]);
                return;
            case "vanilla":
                vanilla(c[1].equals("city"), Double.parseDouble(c[2]), Double.parseDouble(c[3]), c[4]);
                return;
            case "hold":
                if (!running) {
                    throw new IllegalStateException("SOSDET rig: hold needs a run going");
                }
                lastStep = Engine.step();
                limit(lastStep);
                finish();
                return;
            case "makehuman":
                event("makehuman", RigHumans.make(rest(c)));
                return;
            case "newworld":
                event("newworld", RigHumans.newWorld(rest(c)));
                return;
            case "humans":
                event("humans", RigHumans.state());
                return;
            case "localhuman":
                Engine.localHuman(Integer.parseInt(c[1]));
                event("localhuman", "\"slot\":" + Integer.parseInt(c[1]));
                return;
            case "pchuman": // pchuman <pc> <slot>
                Engine.pcHuman(Integer.parseInt(c[1]), Integer.parseInt(c[2]));
                event("pchuman", "\"pc\":" + c[1] + ",\"slot\":" + c[2]);
                return;
            case "dumpat": // dumpat <step>: the world's state dumped right after step <step> (SOS-82)
                dumpAtStep = Long.parseLong(c[1]);
                event("dumpat", "\"step\":" + dumpAtStep);
                return;
            case "dumpreload": // dumpreload <step> [prefix,prefix]: this copy reloads its own game, with dumps (SOS-82)
                dumpReloadStep = Long.parseLong(c[1]);
                dumpRestore = c.length > 2 ? c[2].split(",") : new String[0];
                event("dumpreload", "\"step\":" + dumpReloadStep);
                return;
            case "viewat": // viewat <step> <viewer slot> <owner slot> <end step or -1> <owner's rig folder>: a city view (SOS-82)
                viewStep = Long.parseLong(c[1]);
                viewViewer = Integer.parseInt(c[2]);
                viewOwner = Integer.parseInt(c[3]);
                viewEndStep = Long.parseLong(c[4]);
                viewDir = Paths.get(rest(Arrays.copyOfRange(c, 4, c.length)));
                event("viewat", "\"step\":" + viewStep);
                return;
            case "viewbattle": // viewbattle <steps> <end steps or -1>: after the owner's battle froze, a watch (SOS-109)
                viewBattleAfter = Long.parseLong(c[1]);
                viewBattleEnd = Long.parseLong(c[2]);
                event("viewbattle", "\"after\":" + viewBattleAfter + ",\"end\":" + viewBattleEnd);
                return;
            case "viewjoin": // viewjoin <steps> <viewer slot>: a second viewer joins the view <steps> after it began (SOS-151)
                viewJoinAfter = Long.parseLong(c[1]);
                viewJoiner = Integer.parseInt(c[2]);
                event("viewjoin", "\"after\":" + viewJoinAfter + ",\"viewer\":" + viewJoiner);
                return;
            case "viewlimits": // viewlimits <catch-up s> <keep-up s> <steps>: shorter view limits (SOS-82, M2)
                Engine.viewLimits(Double.parseDouble(c[1]), Double.parseDouble(c[2]), Integer.parseInt(c[3]));
                event("viewlimits", "\"catchUp\":" + c[1] + ",\"keepUp\":" + c[2] + ",\"steps\":" + c[3]);
                return;
            case "viewstall": // viewstall <step> <ms>: the viewer's frame stalls once (SOS-82, M2)
                viewStallStep = Long.parseLong(c[1]);
                viewStallMs = Long.parseLong(c[2]);
                event("viewstall", "\"at\":" + viewStallStep + ",\"ms\":" + viewStallMs);
                return;
            case "rejoinout": // rejoinout: copy 1 writes the host's rejoin files right after its wresyncsavegame save (SOS-193)
                rejoinOut = true;
                event("rejoinoutat", "");
                return;
            case "rejoin": // rejoin <world save> <world resync state> <slot>: at the run's start, every copy loads that world and thaws the slot (SOS-193)
                rejoinWorld = Path.of(c[1]);
                rejoinState = Path.of(c[2]);
                rejoinSlot = Integer.parseInt(c[3]);
                event("rejoinat", "\"slot\":" + rejoinSlot);
                return;
            case "freezehuman": // freezehuman <slot>: the host freezes a human whose copy was held (SOS-193)
                Engine.freezeHuman(Integer.parseInt(c[1]));
                event("freezehuman", "\"slot\":" + c[1] + ",\"step\":" + Engine.step());
                return;
            case "freezeatstart": { // freezeatstart <slot>: at step 0, a resume keeps a missing player's human frozen (plan 0021)
                int slot = Integer.parseInt(c[1]);
                String refused = Engine.freezeAtStartRefusal(slot);
                if (refused == null) {
                    Engine.freezeHumanAtStart(slot);
                }
                event("freezeatstart", "\"slot\":" + slot + ",\"refused\":"
                        + (refused == null ? "null" : "\"" + refused.replace("\"", "'") + "\""));
                return;
            }
            case "removehuman": // removehuman <slot>: the host removes a human whose copy was held (SOS-66)
                Engine.removeHuman(Integer.parseInt(c[1]));
                event("removehuman", "\"slot\":" + c[1] + ",\"step\":" + Engine.step());
                return;
            case "savegame":
                event("savegame", RigHumans.save(dir.resolve(c[1])));
                return;
            case "roundtrip":
                roundTrip(dir.resolve(c[1]), dir.resolve(c[2]));
                return;
            case "hash":
                event("hash", String.format(Locale.ROOT, "\"battle\":\"%016x\",\"city\":\"%016x\"", battleHash(), cityHash()));
                return;
            default:
                event("error", "\"message\":\"unknown command: " + clean(String.join(" ", c)) + "\"");
            }
        }

        /** Loads {@code from}, then saves to {@code to} before any frame runs, and compares the two (SOS-46). */
        private void roundTrip(Path from, Path to) {
            event("loading", "\"save\":\"" + clean(from.getFileName().toString()) + "\"");
            new GameLoader(from) {
                @Override
                public void doAfterSet() {
                    GAME.SPEED.speedSet(0);
                    try {
                        event("roundtrip", RigHumans.save(to) + "," + RigHumans.compare(from, to));
                    } catch (IOException | RuntimeException e) {
                        event("error", "\"command\":\"roundtrip\",\"message\":\"" + clean(e.toString()) + "\"");
                    }
                }
            }.set();
        }

        /** What a player sees, read between frames as the UI reads it: never changes the game. */
        private String state() {
            Faction p = FACTIONS.player();
            String raider = GAME.raiders().current.current() == null ? "" : clean(GAME.raiders().current.current().name);
            return String.format(Locale.ROOT, "\"step\":%d,\"day\":%.2f,\"people\":%d,\"soldiers\":%d,\"credits\":%.0f,"
                    + "\"invasion\":%b,\"raider\":\"%s\",\"armies\":%d,\"running\":%b",
                    Engine.active() ? Engine.step() : -1, TIME.currentSecond() / TIME.secondsPerDay(),
                    STATS.POP().POP.data(null).get(null), GAME.ARMIES().player().men(), p.credits().getD(),
                    SETT.INVADOR().invading(), raider, p.armies().all().size(), running);
        }

        private static String rest(String[] c) {
            return String.join(" ", Arrays.copyOfRange(c, 1, c.length));
        }

        // ------------------------------------------------------------ runs

        /** The UI call behind one player action, queued to run after this frame's update, outside the step. */
        /** The commanders command: each army's divisions and artillery to a PC, the AI, or split between two PCs. */
        private void commanders(String army0, String army1) {
            int[] byDivision = new int[GAME.ARMIES().divisions().size()];
            int[] artillery = new int[GAME.ARMIES().armies().size()];
            String[] specs = {army0, army1};
            for (int a = 0; a < specs.length; a++) {
                String[] pcs = specs[a].split("/");
                int first = commander(pcs[0]);
                int second = pcs.length > 1 ? commander(pcs[1]) : first;
                LIST<game.battle.div.Div> divs = GAME.ARMIES().armies().get(a).divisions();
                int withMen = 0;
                for (int i = 0; i < divs.size(); i++) {
                    withMen += divs.get(i).menNrOf() > 0 ? 1 : 0;
                }
                int seen = 0;
                for (int i = 0; i < divs.size(); i++) {
                    boolean manned = divs.get(i).menNrOf() > 0;
                    byDivision[divs.get(i).index()] = manned && seen++ >= (withMen + 1) / 2 ? second : first;
                }
                artillery[a] = first;
            }
            Engine.commanders(byDivision, artillery);
            event("commanders", "\"army0\":\"" + army0 + "\",\"army1\":\"" + army1 + "\",\"step\":" + Engine.step());
        }

        private static int commander(String pc) {
            return pc.equals("ai") ? Engine.AI : Integer.parseInt(pc);
        }

        /** The inbattle action, once its steps after the map battle's Start have passed. */
        private void inBattle() {
            BattleState b = VIEW.b().state();
            if (b == null || b.deploying()) {
                return;
            }
            if (inBattleFrom < 0) {
                inBattleFrom = Engine.step();
            }
            if (Engine.step() - inBattleFrom < inBattleAfter) {
                return;
            }
            String[] a = inBattleAction;
            inBattleAction = null;
            playerAction(a);
            event("inbattle", "\"action\":\"" + clean(String.join(" ", a)) + "\",\"step\":" + Engine.step());
        }

        private void playerAction(String[] a) {
            if (!(LawActions.run(a) || RoomActions.run(a) || EmploymentActions.run(a) || MilitaryActions.run(a)
                    || NameActions.run(a) || ToolActions.run(a) || CopyActions.run(a)
                    || WorldActions.run(a))) {
                throw new IllegalArgumentException("SOSDET rig: no player action " + a[0]);
            }
        }

        private void run(boolean cityRun, long steps, double speed, String runTag) throws ReflectiveOperationException, IOException {
            if (!Engine.active()) {
                throw new IllegalStateException("SOSDET rig: run needs a session (begin)");
            }
            city = cityRun;
            tag = runTag;
            if (!city) {
                // Battle start is step 0, inside the simulation (hook B12); then what the Start button does besides.
                Engine.atStepZero(() -> VIEW.b().state().deploy());
                hideDeployPanel();
            }
            VIEW.inters().load.deactivate(); // the "click to continue" screen after a load would pause the game
            log = Files.newBufferedWriter(dir.resolve(tag + ".csv"), StandardCharsets.UTF_8);
            log.write("step,hash,men,gameSeconds\n");
            openTiming();
            startStallSampler(dir.resolve(tag + "-stalls.txt"));
            if (rejoinWorld != null) {
                rejoin();
            }
            Engine.resetStats();
            long from = Engine.step();
            lastStep = steps > 0 ? from + steps : Long.MAX_VALUE; // 0: until hold
            if (resyncStep >= 0) {
                limit(Math.min(lastStep, resyncStep)); // held there for the resync save
            } else if (worldStep >= 0) {
                limit(Math.min(lastStep, worldStep)); // held there for the world save or load
            } else if (wresyncStep >= 0) {
                limit(Math.min(lastStep, wresyncStep)); // held there for the world resync
            } else {
                runOn();
            }
            this.speed = speed;
            started = System.nanoTime();
            running = true;
            GAME.SPEED.speedSet(speed);
            event("running", String.format(Locale.ROOT, "\"tag\":\"%s\",\"city\":%b,\"fromStep\":%d,\"toStep\":%d,\"speed\":%.1f",
                    tag, city, from, steps > 0 ? lastStep : -1, speed));
        }

        /** The timing baseline: no session, the game's own stepping and threads, for this much game time. */
        private void vanilla(boolean cityRun, double seconds, double speed, String runTag) throws ReflectiveOperationException,
                IOException {
            if (Engine.active()) {
                throw new IllegalStateException("SOSDET rig: vanilla runs without a session (end)");
            }
            city = cityRun;
            tag = runTag;
            vanilla = true;
            if (!city) {
                VIEW.b().state().deploy();
                hideDeployPanel();
            }
            VIEW.inters().load.deactivate();
            openTiming();
            gameSeconds = 0;
            gameSecondsLeft = seconds;
            subSteps = 0;
            started = System.nanoTime();
            running = true;
            GAME.SPEED.speedSet(speed);
            event("running", String.format(Locale.ROOT, "\"tag\":\"%s\",\"city\":%b,\"vanilla\":true,\"seconds\":%.1f,\"speed\":%.1f",
                    tag, city, seconds, speed));
        }

        private void openTiming() throws IOException {
            timing = Files.newBufferedWriter(dir.resolve(tag + "-timing.csv"), StandardCharsets.UTF_8);
            timing.write("updateNanos,gameSeconds\n");
            frameGameSeconds = 0;
            pendingGameSeconds = -1;
        }

        private void flushLog() {
            try {
                log.flush();
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot flush the hash log", e);
            }
        }

        private void finish() {
            running = false;
            sampling = false;
            GAME.SPEED.speedSet(0);
            String end = Long.toHexString(stateHash());
            try {
                timing.close();
                if (!vanilla) {
                    log.write("end," + end + "," + men() + "\n");
                    log.close();
                }
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot close the logs", e);
            }
            if (vanilla) {
                vanilla = false;
                event("finished", String.format(Locale.ROOT, "\"tag\":\"%s\",\"vanilla\":true,\"endStep\":%d,\"gameSeconds\":%.2f,"
                        + "\"endHash\":\"%s\",\"men\":%d,\"wallSeconds\":%.1f,\"stats\":{}", tag, subSteps, gameSeconds, end, men(),
                        (System.nanoTime() - started) / 1e9));
                return;
            }
            if (ownCity && Engine.active()) {
                for (int slot : sosdet.game.GameHumans.get().slots()) {
                    if (Engine.frozen(slot)) {
                        note("at the end, " + sosdet.rig.act.WorldActions.frozenProbe(slot)); // SOS-193
                    }
                }
            }
            event("finished", String.format(Locale.ROOT, "\"tag\":\"%s\",\"endStep\":%d,\"endHash\":\"%s\",\"men\":%d,\"wallSeconds\":%.1f,"
                    + "\"pacedFrames\":%d,\"pacedSeconds\":%.1f,\"longestHoldSeconds\":%.2f,\"capacity\":%d,\"stats\":%s", tag,
                    Engine.step(), end, men(), (System.nanoTime() - started) / 1e9, Engine.heldFrames(), Engine.heldSeconds(),
                    Engine.longestHoldSeconds(), Engine.capacity(), Engine.stats().toJson()));
        }

        /** Step 1: the debug panel's invasion. Step 2: its launch (the end of the warning): the army enters the city. */
        private void invasion(long step) {
            try {
                Object invador = SETT.INVADOR();
                if (step == 1) {
                    Method invade = invador.getClass().getDeclaredMethod("invade", int.class, double.class);
                    invade.setAccessible(true);
                    invade.invoke(invador, invadeMen, 0.2);
                } else if (step == 2) {
                    for (Object active : (Iterable<?>) field(invador, "active")) {
                        Method launch = active.getClass().getDeclaredMethod("launch");
                        launch.setAccessible(true);
                        launch.invoke(active);
                        break;
                    }
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("SOSDET rig: invasion failed at step " + step, e);
            }
            VIEW.inters().messages.hide();
        }

        /** What the Start button does besides deploy(): hide the deployment panel, which pauses every frame. */
        private static void hideDeployPanel() throws ReflectiveOperationException {
            Object manager = field(VIEW.b(), "uiManager");
            for (Object inter : (Iterable<?>) field(manager, "inters")) {
                if (inter.getClass().getName().equals("view.battle.IDeploy")) {
                    Method hide = Class.forName("view.interrupter.Interrupter").getDeclaredMethod("hide");
                    hide.setAccessible(true);
                    hide.invoke(inter);
                }
            }
        }

        // ------------------------------------------------------------ battle saves

        /** Generates a field battle next to the player's capital, as the debug tool does, and saves it as __battle. */
        private void generate(int seed, int menPerSide, int artillery) throws ReflectiveOperationException {
            int wx = FACTIONS.player().capitolRegion().cx() + 3;
            int wy = FACTIONS.player().capitolRegion().cy();
            Method save = BattleState.class.getDeclaredMethod("save", String.class);
            save.setAccessible(true);
            save.invoke(null, "__beforeBattle");
            if (!PATHS.local().save().exists("__battle")) {
                PATHS.local().save().create("__battle");
            }
            RND.setSeed(seed);
            BattleStateSpec spec = new BattleStateSpec();
            fillSide(spec.player, menPerSide, artillery, wx, wy);
            fillSide(spec.enemy, menPerSide, artillery, wx + 1, wy);
            Constructor<BattleState> ctor = BattleState.class.getDeclaredConstructor(BattleStateExiter.class, Path.class);
            ctor.setAccessible(true);
            BattleState state = ctor.newInstance(exiter(), PATHS.local().save().get("__battle"));
            Field tiles = BattleState.class.getDeclaredField("deploymentTiles");
            tiles.setAccessible(true);
            Class<?> generator = Class.forName("game.battle.state.BattleStateGenerator");
            Constructor<?> generatorCtor = generator.getDeclaredConstructor();
            generatorCtor.setAccessible(true);
            Method generateMethod = generator.getDeclaredMethod("generate", BattleState.class, BattleStateSpec.class, Rec.class);
            generateMethod.setAccessible(true);
            generateMethod.invoke(generatorCtor.newInstance(), state, spec, tiles.get(state));
            save.invoke(null, "__battle");
            event("generated", String.format(Locale.ROOT, "\"seed\":%d,\"menPerSide\":%d,\"artillery\":%d,\"artilleryTypes\":%d,\"battle\":\"%016x\"",
                    seed, menPerSide, artillery, SETT.ROOMS().ARTILLERY.size(), battleHash()));
        }

        private void loadBattle(String name) {
            Path path = PATHS.local().save().get(name);
            event("loading", "\"save\":\"" + clean(name) + "\"");
            new GameLoader(path) {
                @Override
                public void doAfterSet() {
                    BattleState.setLoaded(exiter(), path, true);
                }
            }.set();
        }

        private static BattleStateExiter exiter() {
            return new BattleStateExiter() {
                @Override
                public void afterExit(BattleStateResult res) {
                }
            };
        }

        private static void fillSide(BattleStateSpec.SpecSide side, int men, int artillery, int wx, int wy) {
            // Artillery pieces, spread evenly over the artillery types (the first types take the remainder).
            int types = SETT.ROOMS().ARTILLERY.size();
            for (int t = 0; t < types; t++) {
                side.artillery[SETT.ROOMS().ARTILLERY.get(t).typeIndex()] = artillery / types + (t < artillery % types ? 1 : 0);
            }
            int perDiv = Config.battle().MEN_PER_DIVISION;
            int divs = Math.min(Config.battle().DIVISIONS_PER_ARMY, (men + perDiv - 1) / perDiv);
            side.wCoo.set(wx, wy);
            side.moraleBase = 1.0;
            for (int i = 0; i < divs; i++) {
                side.divs.add(division(Math.min(perDiv, men - i * perDiv)));
            }
        }

        private static DivGeneration division(int men) {
            final Race race = RACES.all().rnd();
            final var type = GAME.battle().types.rnd(race, FACTIONS.player(), RND.rFloat());
            final String name = "" + race.info.armyNames.rnd();
            final int banner = RND.rInt(GAME.ARMIES().banners.size());
            final double training = RND.rFloat();
            final double equipment = RND.rFloat();
            final double experience = RND.rFloat();
            DIV_SPEC spec = new DIV_SPEC() {
                @Override
                public double training(StatTraining t) {
                    return type.training(t) * training;
                }

                @Override
                public double equip(EquipBattle e) {
                    return type.equip(e) * equipment;
                }

                @Override
                public Race race() {
                    return race;
                }

                @Override
                public int men() {
                    return men;
                }

                @Override
                public Faction faction() {
                    return null;
                }

                @Override
                public double experience() {
                    return experience;
                }

                @Override
                public CharSequence name() {
                    return name;
                }

                @Override
                public int bannerI() {
                    return banner;
                }
            };
            return new DivGeneration(spec, spec);
        }

        // ------------------------------------------------------------ hashes

        /** FNV-1a over every soldier in a division: index, id, position, speed, injuries, division (SOS-11). */
        private static long battleHash() {
            long h = 0xcbf29ce484222325L;
            ENTITY[] all = SETT.ENTITIES().getAllEnts();
            int max = Math.min(all.length, SETT.ENTITIES().Imax() + 1);
            for (int i = 0; i < max; i++) {
                ENTITY e = all[i];
                if (!(e instanceof Humanoid) || e.isRemoved()) {
                    continue;
                }
                Humanoid s = (Humanoid) e;
                if (s.division() == null) {
                    continue;
                }
                h = mix(h, i);
                h = mix(h, e.id());
                h = mix(h, e.body().x1());
                h = mix(h, e.body().y1());
                h = mix(h, Double.doubleToLongBits(e.speed.x()));
                h = mix(h, Double.doubleToLongBits(e.speed.y()));
                h = mix(h, Double.doubleToLongBits(STATS.NEEDS().INJURIES.COUNT.indu().getD(s.indu())));
                h = mix(h, s.division().index());
            }
            return h;
        }

        /** FNV-1a over every entity (people and animals): index, type, id, position, speed; people also injuries (SOS-23). */
        private static long cityHash() {
            long h = 0xcbf29ce484222325L;
            ENTITY[] all = SETT.ENTITIES().getAllEnts();
            int max = Math.min(all.length, SETT.ENTITIES().Imax() + 1);
            for (int i = 0; i < max; i++) {
                ENTITY e = all[i];
                if (e == null || e.isRemoved()) {
                    continue;
                }
                h = mix(h, i);
                h = mix(h, e.getClass().getName().hashCode());
                h = mix(h, e.id());
                h = mix(h, e.body().x1());
                h = mix(h, e.body().y1());
                h = mix(h, Double.doubleToLongBits(e.speed.x()));
                h = mix(h, Double.doubleToLongBits(e.speed.y()));
                if (e instanceof Humanoid) {
                    h = mix(h, Double.doubleToLongBits(STATS.NEEDS().INJURIES.COUNT.indu().getD(((Humanoid) e).indu())));
                }
            }
            return h;
        }

        private static long mix(long h, long v) {
            for (int b = 0; b < 8; b++) {
                h ^= (v >>> (8 * b)) & 0xff;
                h *= 0x100000001b3L;
            }
            return h;
        }

        /** Battle: the player's soldiers. City: every person. */
        private int men() {
            if (!city) {
                return GAME.ARMIES().player().men();
            }
            int n = 0;
            ENTITY[] all = SETT.ENTITIES().getAllEnts();
            int max = Math.min(all.length, SETT.ENTITIES().Imax() + 1);
            for (int i = 0; i < max; i++) {
                if (all[i] instanceof Humanoid && !all[i].isRemoved()) {
                    n++;
                }
            }
            return n;
        }

        // ------------------------------------------------------------ output

        private static Object field(Object o, String name) throws ReflectiveOperationException {
            for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(o);
                } catch (NoSuchFieldException e) {
                    // not declared here; try the superclass
                }
            }
            throw new NoSuchFieldException("SOSDET rig: no field " + name + " in " + o.getClass());
        }

        private static String clean(String s) {
            return s.replace("\\", "/").replace("\"", "'");
        }

        private void event(String name, String fields) {
            String line = "{\"event\":\"" + name + "\"" + (fields.isEmpty() ? "" : "," + fields) + "}" + System.lineSeparator();
            try {
                Files.write(eventsFile, line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new IllegalStateException("SOSDET rig: cannot write " + eventsFile, e);
            }
        }

        @Override
        public void save(FilePutter file) {
        }

        @Override
        public void load(FileGetter file) throws IOException {
        }
    }
}
