package sosdet.rig.act;

import game.GAME;
import game.battle.div.Div;
import game.event.engine.EVENT_HANDLER;
import game.event.engine.Event;
import game.faction.FACTIONS;
import game.faction.diplomacy.DIP;
import game.faction.diplomacy.deal.Deal;
import game.faction.npc.FactionNPC;
import game.faction.player.emmi.EmiTypeRoy;
import game.faction.royalty.Royalty;
import game.faction.royalty.opinion.ROPINION;
import game.boosting.superb.SuperSpec.SuperSpecImp;
import game.raiding.Raider;
import game.raiding.RaidingCurrent;
import init.race.RACES;
import init.trade.TR;
import settlement.stats.STATS;
import sosdet.Engine;
import sosdet.Hooks;
import sosdet.game.cmd.Diplomacy;
import sosdet.game.cmd.Events;
import sosdet.game.cmd.World;
import sosdet.game.deal.DealBook;
import sosdet.rig.Rig;
import world.WORLD;
import world.army.AD;
import world.army.ADDiv;
import world.army.WDivRegional;
import world.entity.army.WArmy;
import world.entity.army.WArmyState;
import world.map.regions.Region;
import world.region.RD;
import world.region.building.RDBuilding;

/**
 * The rig's scripted player: the world map, diplomacy and event answers, each the call the game's UI makes (SOS-35).
 * Where the hook sits at the UI's call site, the action makes the hooked call as that site does. An army is the
 * player's army by its place in the faction's list (-1 the last); "the NPC" is the first active NPC faction by index;
 * "the capital" is the player's capital region. Names are one word.
 */
public final class WorldActions {

    private WorldActions() {
    }

    /** sallyother: waiting for a world prompt that asks another human (test tooling: one rig process, one run). */
    private static boolean sallyAwaiting;

    /** -N in wrelations, wnpcstance and wdealnpc: the N-th free NPC, picked once (test tooling: one rig process, one run). */
    private static final java.util.Map<Integer, FactionNPC> freePicks = new java.util.HashMap<>();

    /** whover: the capital the map shows as hovered, every frame (test tooling: one rig process, one run). */
    private static Region hovering;
    /** Copy 1's last carved city-state's region, to un-carve (SOS-184); -1 for none. Rig tooling only. */
    private static int carved = -1;

    /**
     * After each frame, outside the step, as the prompt answers: with {@code sallyother} queued, sallies out once a
     * world-battle prompt that asks another human is open, such as the besieger's siege window (SOS-92).
     */
    public static void afterFrame() {
        if (hovering != null) {
            WORLD.OVERLAY().regionOutline.add(hovering); // the map's hover lasts one frame
        }
        if (!sallyAwaiting || Hooks.worldPrompt() == null || Hooks.worldPromptHuman() == FACTIONS.player().index()) {
            return;
        }
        sallyAwaiting = false;
        String why = Engine.sallyRefusal();
        if (why != null) {
            Rig.note("sally during slot " + Hooks.worldPromptHuman() + "'s prompt refused: " + why);
            return;
        }
        Engine.sallyOut();
        Rig.note("sallies out during slot " + Hooks.worldPromptHuman() + "'s prompt "
                + Hooks.worldPrompt().getClass().getName() + " at step " + Engine.step());
    }

    /** Queues the action named by {@code a[0]} to run outside the step; false if this area has no such action. */
    public static boolean run(String[] a) {
        switch (a[0]) {
        case "wlook": { // wlook X Y [Z]: the world view, zoomed out Z times (1), on that tile, for a screenshot (with --window)
            int x = Integer.parseInt(a[1]);
            int y = Integer.parseInt(a[2]);
            int z = a.length > 3 ? Integer.parseInt(a[3]) : 1;
            Rig.later(() -> {
                view.main.VIEW.world().activate();
                view.main.VIEW.world().window.setZoomout(z);
                view.main.VIEW.world().window.centererTile.set(x, y);
            });
            return true;
        }
        case "whover": { // whover SLOT: the map shows that human's capital as hovered, for a screenshot (with --window)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> hovering = FACTIONS.getByIndex(slot).capitolRegion());
            return true;
        }
        case "wshot": // wshot: a screenshot into the copy's data folder
            Rig.later(() -> snake2d.CORE.getGraphics().makeScreenShot());
            return true;
        case "wwalkto": { // wwalkto <army> <slot>: the army walks the route to that human's capital, stopping 2 tiles short
            int army = Integer.parseInt(a[1]);
            int slot = Integer.parseInt(a[2]);
            Rig.later(() -> {
                WArmy w = army(army);
                world.map.regions.Region to = world.WORLD.REGIONS().getByIndex(slot);
                int x = -1;
                int y = -1;
                double best = Double.MAX_VALUE;
                for (snake2d.pathing.PathTile p = world.WORLD.PATH().path(w.ctx(), w.cty(), to.cx(), to.cy()); p != null; p = p.getParent()) {
                    double d = Math.hypot(p.x() - to.cx(), p.y() - to.cy());
                    if (d >= 2 && d < best) {
                        best = d;
                        x = p.x();
                        y = p.y();
                    }
                }
                if (x < 0) {
                    throw new IllegalStateException("no route to slot " + slot);
                }
                w.setDestination(x, y);
                Rig.note("wwalkto " + slot + " toward " + x + "," + y);
            });
            return true;
        }
        case "wnewarmy": { // wnewarmy [army]: a new army at the capital, as the autopilot's army (SOS-122), which the
            // step skips when this human has an army already; with an army, a new one on that army's tile (SOS-249)
            boolean beside = a.length > 1;
            int at = beside ? Integer.parseInt(a[1]) : -1;
            Rig.later(() -> {
                int armies = FACTIONS.player().armies().all().size();
                if (beside && (at < 0 || at >= armies)) {
                    Rig.note("wnewarmy: no army " + at + " (this human has " + armies + "), so no new army");
                    return;
                }
                WArmy w = beside ? army(at) : null;
                if (!World.armyCreate(w == null ? -1 : w.ctx(), w == null ? -1 : w.cty())) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wmove": { // wmove <army> <dx> <dy>: the army tool's move order, to a tile this far from the army
            int army = Integer.parseInt(a[1]);
            int dx = Integer.parseInt(a[2]);
            int dy = Integer.parseInt(a[3]);
            Rig.later(() -> {
                WArmy w = army(army);
                w.setDestination(w.ctx() + dx, w.cty() + dy);
            });
            return true;
        }
        case "wstop": { // wstop <army>: the army panel's stop button
            int army = Integer.parseInt(a[1]);
            Rig.later(() -> army(army).stop());
            return true;
        }
        case "wraid": { // wraid <army> 1|0: the army panel's raid toggle
            int army = Integer.parseInt(a[1]);
            boolean raid = a[2].equals("1");
            Rig.later(() -> army(army).raid(raid));
            return true;
        }
        case "wintercept": { // wintercept <army> <other army>: the army tool on another army (may start a battle)
            int army = Integer.parseInt(a[1]);
            int other = Integer.parseInt(a[2]);
            Rig.later(() -> army(army).intercept(army(other)));
            return true;
        }
        case "warmystate": { // warmystate <army>: notes the army's state, tile, path and target (a probe for the run log)
            int army = Integer.parseInt(a[1]);
            Rig.later(() -> {
                WArmy w = army(army);
                WArmy t = w.intercepting();
                Rig.note("army " + w.armyIndex() + " " + w.state().name(w) + " at " + w.ctx() + "," + w.cty() + " path "
                        + (w.path().isValid() ? w.path().destX() + "," + w.path().destY() + " left " + w.path().remaining() : "none")
                        + (t == null ? "" : " target " + t.armyIndex() + " at " + t.ctx() + "," + t.cty() + " " + t.state().name(t))
                        // SOS-71: whether a world-battle prompt holds it in place, and where it stands below a tile
                        + " step " + Engine.step() + " held " + Hooks.armyHeld(w) + " prompt "
                        + (Hooks.worldPrompt() == null ? "none" : Hooks.worldPrompt().getClass().getSimpleName() + " asks " + Hooks.worldPromptHuman())
                        + " px " + w.body().cX() + "," + w.body().cY() + " next " + w.path().x() + "," + w.path().y()
                        + " men " + AD.men(null).get(w));
            });
            return true;
        }
        case "wsprite": { // wsprite <army>: what the army's sprite asks each frame it is drawn (WPath.moving), on this PC only (PT3)
            int army = Integer.parseInt(a[1]);
            Rig.later(() -> {
                WArmy w = army(army);
                w.path().moving(w.body());
            });
            return true;
        }
        case "wcorrupt": { // wcorrupt [army]: a test desync, on this PC only (SOS-52): the second human's rebellion
            // timer +1000 s (in the world hash, kept in SOSDET_EVENTS); with an army, also that army's move remainder
            // (the PT3 kind, outside the hash until the army moves)
            int army = a.length > 1 ? Integer.parseInt(a[1]) : -1;
            Rig.later(() -> {
                try {
                    java.lang.reflect.Field timer = game.events.world.EventWorldRebellion.class.getDeclaredField("timer");
                    timer.setAccessible(true);
                    double[] t = (double[]) timer.get(GAME.events().rebellion);
                    t[1] += 1000;
                    if (army >= 0) {
                        java.lang.reflect.Field movement = world.map.pathing.WPath.class.getDeclaredField("movement");
                        movement.setAccessible(true);
                        movement.setFloat(army(army).path(), 0.9f);
                    }
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("SOSDET rig: wcorrupt", e);
                }
                Rig.note("corrupted step " + Engine.step() + " rebellion timer of human 2" + (army >= 0 ? ", army " + army + " remainder" : ""));
            });
            return true;
        }
        case "wstatus": // wstatus: notes the player's slot, treasury, capital, regions, armies and wars (a probe for an agent player)
            Rig.later(() -> Rig.note(status()));
            return true;
        case "wtrade": // wtrade: notes each human's trade partners (the capitals its traders reach, SOS-77) and its stance with
            // every other human, read as that human between steps (SOS-101)
            Rig.later(() -> Rig.note(tradeRoutes()));
            return true;
        case "wcaravans": // wcaravans: notes this PC's human, the caravans to each human's capital, and what vanilla's
            // inbound list (the world map's top-left caravan button) counts on this PC, between steps (SOS-147)
            Rig.later(() -> Rig.note(caravans()));
            return true;
        case "wroutes": // wroutes: notes the capitals, and between every two humans the tiles apart, the path armies and
            // caravans walk, the land it crosses, and whether the market's own walk reaches (SOS-120)
            Rig.later(() -> Rig.note(humanRoutes()));
            return true;
        case "wstock": { // wstock N: notes NPC N's goods, rates and total rates, and every recipe's boost for it (the 2026-11-01 desync)
            int npc = Integer.parseInt(a[1]);
            Rig.later(() -> Rig.note(npcStock(npc)));
            return true;
        }
        case "wregion": { // wregion R: notes region R's info: centre, area, climate, terrain, moisture, owner (SOS-184, SOS-185)
            int r = Integer.parseInt(a[1]);
            Rig.later(() -> Rig.note(sosdet.game.GameCarve.describe(WORLD.REGIONS().getByIndex(r))));
            return true;
        }
        case "whumanregions": // whumanregions: notes every human's capital region info (SOS-185)
            Rig.later(() -> {
                StringBuilder b = new StringBuilder();
                for (int h : Hooks.humanSlots()) {
                    b.append("human ").append(h).append(": ")
                            .append(sosdet.game.GameCarve.describe(FACTIONS.getByIndex(h).capitolRegion())).append(" | ");
                }
                Rig.note(b.toString());
            });
            return true;
        case "wedicts": { // wedicts [npc]: every human's race edicts and Distant values; npc: the NPCs whose capitals have edicts (plan 0025)
            boolean npcs = a.length > 1 && a[1].equals("npc");
            Rig.later(() -> Rig.note(npcs ? npcEdicts() : humanEdicts()));
            return true;
        }
        case "wslots": // wslots: every faction slot that is a human or holds land: kind, capitol, regions; the free ones
            Rig.later(() -> Rig.note(slots()));
            return true;
        case "wlayout": // wlayout: notes the digest of the world's layout (each tile's region, roads, path steps) (SOS-184)
            Rig.later(() -> Rig.note(String.format(java.util.Locale.ROOT, "layout %016x, active regions %d",
                    sosdet.game.GameCarve.layoutDigest(), WORLD.REGIONS().active().size())));
            return true;
        case "wcarvespots": { // wcarvespots N: notes the first N spots inside a region and on a border (SOS-184)
            int n = Integer.parseInt(a[1]);
            Rig.later(() -> Rig.note(carveSpots(n)));
            return true;
        }
        case "wcarvecases": // wcarvecases: notes the first spot for each of the split rule's cases (SOS-186)
            Rig.later(() -> Rig.note(carveCases()));
            return true;
        case "wcarveprobe": { // wcarveprobe X Y: notes why a city-state can't be carved there, or "fits" (SOS-184)
            int x = Integer.parseInt(a[1]);
            int y = Integer.parseInt(a[2]);
            Rig.later(() -> {
                String p = sosdet.game.GameCarve.problem(x, y);
                Rig.note("carve " + x + "," + y + ": " + (p == null ? "fits" : p));
            });
            return true;
        }
        case "wcarved": // wcarved: notes the carved region (copy 1 knows the carve; others look it up by centre) and the
            // paths from each linked town to it (SOS-184)
            Rig.later(() -> Rig.note(carvedReport()));
            return true;
        case "wmap": { // wmap X1 Y1 X2 Y2: notes the terrain and walking edges of those tiles (SOS-120)
            int x1 = Integer.parseInt(a[1]);
            int y1 = Integer.parseInt(a[2]);
            int x2 = Integer.parseInt(a[3]);
            int y2 = Integer.parseInt(a[4]);
            Rig.later(() -> Rig.note(tileMap(x1, y1, x2, y2)));
            return true;
        }
        case "wfired": // wfired: notes how often each scripted event has fired in this city (the 2026-11-01 desync)
            Rig.later(() -> Rig.note(firedEvents()));
            return true;
        case "wglobal": { // wglobal KEY: this city rolls scripted event KEY, as its roller would (SOS-125)
            String key = a[1];
            Rig.later(() -> Rig.note(rollEvent(key)));
            return true;
        }
        case "wstale": // wstale: moves an NPC's capital and fills the battle table for a moment, and notes what reads
            // them (SOS-129, SOS-130); everything goes back, so copies stay the same
            Rig.later(() -> Rig.note(staleProbe()));
            return true;
        case "wconv": // wconv: notes an NPC king's religion weights read live and as the world part reads them (SOS-121)
            Rig.later(() -> Rig.note(conversionWeights()));
            return true;
        case "wprofile": // wprofile: turns the step profile on (SOS-106), then each call notes each game part's mean ms a step since the last
            Rig.later(() -> Rig.note(Engine.stepProfile()));
            Engine.profileSteps(true);
            return true;
        case "wcompverify": // wcompverify: turns the component search check on (SyxSpeed plan, stage 1), then each call
            // notes the searches compared and those where the dense search differed from vanilla's
            Rig.later(() -> Rig.note(Engine.compVerify(true)));
            return true;
        case "wprod": // wprod: notes the goods window's production and consumption totals of the first goods, and how many
            // workplaces count in them (SOS-102), as that window reads them between steps
            Rig.later(() -> Rig.note(production()));
            return true;
        case "wcredits": // wcredits: notes the player's credits in and out by kind, today and yesterday (a treasury drop's cause)
            Rig.later(() -> Rig.note(credits()));
            return true;
        case "wrelations": { // wrelations [npc slot]: notes the NPC's king, and its stance, stored opinion (each entry), dealings, opinion and trust toward
            // each human, read as that human between steps (the NPC by default: the one wgift gives to; SOS-46 M3)
            int slot = a.length > 1 ? Integer.parseInt(a[1]) : Integer.MIN_VALUE;
            Rig.later(() -> Rig.note(relations(slot == Integer.MIN_VALUE ? npc() : npcArg(slot)))); // -N: the N-th free NPC (SOS-227)
            return true;
        }
        case "wwar": // wwar: notes each human's cached potential enemies (DipWarPlayer, as the next war timer reads them), each
            // with its trust, and the war timer, read as that human between steps (SOS-46 playtest PT1)
            Rig.later(() -> Rig.note(war()));
            return true;
        case "wevents": // wevents: notes each human's war timer and warner, rebellion timer and realm cursor, raid and raid
            // timer, each read as that human between steps (SOS-46 M4)
            Rig.later(() -> Rig.note(events()));
            return true;
        case "wwarnear": { // wwarnear <army> [stronger] [still]: war declared on the faction of the nearest NPC army (stronger
            // and still as for winterceptnear), by the faction screen's deal with Declare war (SOS-32; the attack tool's
            // own-region rule refuses the old route through it, SOS-46)
            int army = Integer.parseInt(a[1]);
            java.util.List<String> flags = java.util.Arrays.asList(a).subList(2, a.length);
            boolean stronger = flags.contains("stronger");
            boolean still = flags.contains("still");
            Rig.later(() -> {
                WArmy w = army(army);
                WArmy best = null;
                long bestD = Long.MAX_VALUE;
                for (int i = 0; i < WORLD.ENTITIES().armies.max(); i++) {
                    WArmy e = WORLD.ENTITIES().armies.tryGet(i);
                    if (e == null || !(e.faction() instanceof FactionNPC) || AD.men(null).get(e) == 0
                            || ((FactionNPC) e.faction()).capitolRegion() == null
                            || (stronger && AD.power().get(e) <= AD.power().get(w))
                            || (still && e.state() != WArmyState.fortified && e.state() != WArmyState.fortifying)) {
                        continue;
                    }
                    long dx = e.ctx() - w.ctx();
                    long dy = e.cty() - w.cty();
                    if (dx * dx + dy * dy < bestD) {
                        bestD = dx * dx + dy * dy;
                        best = e;
                    }
                }
                if (best == null) {
                    throw new IllegalStateException("no NPC army");
                }
                Rig.note("war on faction " + best.faction().index() + ", whose army " + best.armyIndex() + " is at distance "
                        + (long) Math.sqrt(bestD));
                Deal d = new Deal();
                d.setFactionAndClear((FactionNPC) best.faction());
                d.bools.WAR.set(true);
                if (!d.canBeAccepted()) {
                    throw new IllegalStateException("faction " + best.faction().index() + " refuses the war declaration");
                }
                if (!Diplomacy.dealAccept(d)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "winterceptnear": { // winterceptnear <army> [stronger] [still] [slot=<n>]: wintercept on the nearest army at war
            // with the player (a field battle, SOS-32); stronger: only an army of more power, which fights instead of
            // withdrawing; still: only a fortified or fortifying army (a chase after a marching army re-paths and never
            // closes); slot=<n>: only an army of the faction in slot n, such as another human's (SOS-83)
            int army = Integer.parseInt(a[1]);
            java.util.List<String> flags = java.util.Arrays.asList(a).subList(2, a.length);
            boolean stronger = flags.contains("stronger");
            boolean still = flags.contains("still");
            int slot = -1;
            for (String f : flags) {
                if (f.startsWith("slot=")) {
                    slot = Integer.parseInt(f.substring(5));
                }
            }
            int onlySlot = slot;
            Rig.later(() -> {
                WArmy w = army(army);
                WArmy best = null;
                long bestD = Long.MAX_VALUE;
                for (int i = 0; i < WORLD.ENTITIES().armies.max(); i++) {
                    WArmy e = WORLD.ENTITIES().armies.tryGet(i);
                    if (e == null || e.faction() == FACTIONS.player() || AD.men(null).get(e) == 0
                            || (onlySlot >= 0 && (e.faction() == null || e.faction().index() != onlySlot))
                            || (e.faction() != null && !DIP.WAR().is(e.faction(), FACTIONS.player()))
                            || (stronger && AD.power().get(e) <= AD.power().get(w))
                            || (still && e.state() != WArmyState.fortified && e.state() != WArmyState.fortifying)) {
                        continue;
                    }
                    long dx = e.ctx() - w.ctx();
                    long dy = e.cty() - w.cty();
                    if (dx * dx + dy * dy < bestD) {
                        bestD = dx * dx + dy * dy;
                        best = e;
                    }
                }
                if (best == null) {
                    throw new IllegalStateException("no army at war with the player");
                }
                Rig.note("intercepting army " + best.armyIndex() + " at distance " + (long) Math.sqrt(bestD) + ", power "
                        + AD.power().get(best) + " against " + AD.power().get(w));
                w.intercept(best);
            });
            return true;
        }
        case "wbesiege": { // wbesiege <army> <region index>: the army tool on a settlement (starts a siege)
            int army = Integer.parseInt(a[1]);
            int reg = Integer.parseInt(a[2]);
            Rig.later(() -> army(army).besiege(WORLD.REGIONS().getByIndex(reg)));
            return true;
        }
        case "wbesiegenear": { // wbesiegenear <army> [stronger]: wbesiege on the nearest other faction's settlement, one at peace
            // first; stronger: only a faction of more power than the army, whose defenders stand and fight (SOS-32)
            int army = Integer.parseInt(a[1]);
            boolean stronger = a.length > 2 && a[2].equals("stronger");
            Rig.later(() -> {
                WArmy w = army(army);
                Region best = null;
                long bestD = Long.MAX_VALUE;
                for (Region r : WORLD.REGIONS().active()) {
                    if (r.faction() == null || r.faction() instanceof game.faction.player.Player // no other human's (PT5)
                            || (stronger && AD.power().get(r.faction()) <= 2 * AD.power().get(w))) {
                        continue;
                    }
                    long dx = r.cx() - w.ctx();
                    long dy = r.cy() - w.cty();
                    // a faction at peace first: besieging it asks "declare war and besiege?" (cmd.StepPrompts)
                    long d = dx * dx + dy * dy + (DIP.WAR().is(r.faction(), FACTIONS.player()) ? 1L << 40 : 0);
                    if (d < bestD) {
                        bestD = d;
                        best = r;
                    }
                }
                if (best == null) {
                    throw new IllegalStateException("no other faction's settlement");
                }
                Rig.note("besieging region " + best.index() + " of faction " + best.faction().index() + ", power "
                        + AD.power().get(best.faction()) + " against " + AD.power().get(w));
                w.besiege(best);
            });
            return true;
        }
        case "wdisband": { // wdisband <army>: the army panel's disband button
            int army = Integer.parseInt(a[1]);
            Rig.later(() -> army(army).disband());
            return true;
        }
        case "warmyname": { // warmyname <army> <name>: the army panel's name input
            int army = Integer.parseInt(a[1]);
            String name = a[2];
            Rig.later(() -> {
                WArmy w = army(army);
                if (!World.armyName(w, name)) {
                    w.name.clear().add(name);
                }
            });
            return true;
        }
        case "wcreate": { // wcreate <army>: the army list's recruit placer, on that army's tile
            int army = Integer.parseInt(a[1]);
            Rig.later(() -> {
                WArmy w = army(army);
                if (!World.armyCreate(w.ctx(), w.cty())) {
                    WORLD.ENTITIES().armies.create(w.ctx(), w.cty(), FACTIONS.player());
                }
            });
            return true;
        }
        case "wreassign": { // wreassign <army> <division> <to army>: the army panel's reassign picker
            int army = Integer.parseInt(a[1]);
            int div = Integer.parseInt(a[2]);
            int to = Integer.parseInt(a[3]);
            Rig.later(() -> {
                WArmy w = army(army);
                WArmy target = army(to);
                if (!World.divsReassign(w, selected(w, div), target)) {
                    w.divs().get(div).reassign(target);
                }
            });
            return true;
        }
        case "wdivdisband": { // wdivdisband <army> <division>: the army panel's division disband button
            int army = Integer.parseInt(a[1]);
            int div = Integer.parseInt(a[2]);
            Rig.later(() -> {
                WArmy w = army(army);
                if (!World.divsReassign(w, selected(w, div), null)) {
                    w.divs().get(div).disband();
                }
            });
            return true;
        }
        case "wbanner": { // wbanner <army> <division> <banner>: the army panel's banner editor
            int army = Integer.parseInt(a[1]);
            int div = Integer.parseInt(a[2]);
            int banner = Integer.parseInt(a[3]);
            Rig.later(() -> {
                WArmy w = army(army);
                if (!World.divsBanner(w, selected(w, div), banner)) {
                    w.divs().get(div).bannerSet(banner);
                }
            });
            return true;
        }
        case "wdivorder": { // wdivorder <army> <place> <place>: a division card dragged onto another place
            int army = Integer.parseInt(a[1]);
            int after = Integer.parseInt(a[2]);
            int insert = Integer.parseInt(a[3]);
            Rig.later(() -> army(army).divs().insert(after, insert));
            return true;
        }
        case "wtraining": { // wtraining <army> <training index> <0..1>: the editor, on the army's first regional division
            int army = Integer.parseInt(a[1]);
            int t = Integer.parseInt(a[2]);
            double v = Double.parseDouble(a[3]);
            Rig.later(() -> regional(army).target.trainingSet(STATS.BATTLE().TRAINING_ALL.get(t), v));
            return true;
        }
        case "wequip": { // wequip <army> <equipment index> <0..1>: the editor, on the army's first regional division
            int army = Integer.parseInt(a[1]);
            int e = Integer.parseInt(a[2]);
            double v = Double.parseDouble(a[3]);
            Rig.later(() -> regional(army).target.equipSet(STATS.EQUIP().BATTLE_ALL().get(e), v));
            return true;
        }
        case "wmen": { // wmen <army> <men>: the editor's size, on the army's first regional division
            int army = Integer.parseInt(a[1]);
            int men = Integer.parseInt(a[2]);
            Rig.later(() -> regional(army).target.menSet(men));
            return true;
        }
        case "wrace": { // wrace <army> <race index>: the editor's race, on the army's first regional division
            int army = Integer.parseInt(a[1]);
            int race = Integer.parseInt(a[2]);
            Rig.later(() -> regional(army).target.raceSet(RACES.all().get(race)));
            return true;
        }
        case "wrbanner": { // wrbanner <army> <banner>: the editor's banner, on the army's first regional division
            int army = Integer.parseInt(a[1]);
            int banner = Integer.parseInt(a[2]);
            Rig.later(() -> regional(army).target.bannerISet(banner));
            return true;
        }
        case "wartillery": { // wartillery <army> <artillery index> <amount>: the army panel's artillery slider
            int army = Integer.parseInt(a[1]);
            int art = Integer.parseInt(a[2]);
            int v = Integer.parseInt(a[3]);
            Rig.later(() -> AD.supplies().arts().get(art).target.set(army(army), v));
            return true;
        }
        case "wrecruit": { // wrecruit <army> <from army>: the recruit button, with the editor set as that army's first regional division
            int army = Integer.parseInt(a[1]);
            int from = Integer.parseInt(a[2]);
            Rig.later(() -> {
                WArmy w = army(army);
                WDivRegional spec = regional(from);
                if (!w.divs().canAdd() || !World.recruit(w, spec.target)) {
                    throw new IllegalStateException("no room in the army, or no session");
                }
            });
            return true;
        }
        case "wmerc": { // wmerc <army> <mercenary index>: the mercenary screen's recruit button
            int army = Integer.parseInt(a[1]);
            int merc = Integer.parseInt(a[2]);
            Rig.later(() -> {
                if (!World.mercHire(army(army), merc)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wattach": { // wattach <army> <city division>: the city army screen's send out
            int army = Integer.parseInt(a[1]);
            int div = Integer.parseInt(a[2]);
            Rig.later(() -> AD.cityDivs().attach(army(army), cityDiv(div)));
            return true;
        }
        case "wrecall": { // wrecall <city division>: the city army screen's recall
            int div = Integer.parseInt(a[1]);
            Rig.later(() -> AD.cityDivs().attach(null, cityDiv(div)));
            return true;
        }
        case "wregionname": { // wregionname <name>: the region panel's name input, on the capital
            String name = a[1];
            Rig.later(() -> {
                Region reg = capital();
                if (!World.regionName(reg, name)) {
                    reg.info.name().clear().add(name);
                }
            });
            return true;
        }
        case "wedict": { // wedict <race index> <edict index> <1|0>: the population panel's edict box, on the capital
            int race = Integer.parseInt(a[1]);
            int edict = Integer.parseInt(a[2]);
            int v = Integer.parseInt(a[3]);
            Rig.later(() -> {
                if (!World.regionEdict(capital(), RD.RACES().all.get(race), RD.RACES().edicts.all.get(edict), v)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wsqueeze": // wsqueeze: the output panel's squeeze button, on the capital
            Rig.later(() -> {
                if (!World.regionSqueeze(capital())) {
                    RD.OUTPUT().squeze(capital());
                }
            });
            return true;
        case "wbuilding": { // wbuilding <building index> <level>: the building popup, one level drafted and accepted, on the capital
            int b = Integer.parseInt(a[1]);
            int level = Integer.parseInt(a[2]);
            Rig.later(() -> {
                Region reg = capital();
                if (b < 0 || b >= RD.BUILDINGS().all.size()) { // the list answers null past its end (PT4 crash)
                    throw new IllegalArgumentException("no building " + b);
                }
                RDBuilding building = RD.BUILDINGS().all.get(b);
                RD.BUILDINGS().tmp(true, reg).levelSet(building, level);
                if (!World.regionBuildings(reg)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wautonomy": // wautonomy <region index>: the region panel's release button (loses the region)
        case "wabandon": { // wabandon <region index>: the region panel's abandon button (loses the region)
            boolean autonomy = a[0].equals("wautonomy");
            int reg = Integer.parseInt(a[1]);
            Rig.later(() -> {
                Region r = WORLD.REGIONS().getByIndex(reg);
                if (!(autonomy ? World.regionAutonomy(r) : World.regionAbandon(r))) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wattack": { // wattack <region index> <world army index> <1|0 declare war>: the attack tool on the player's
            // region, its garrison attacking a foreign army in it (starts a battle)
            int reg = Integer.parseInt(a[1]);
            int army = Integer.parseInt(a[2]);
            boolean war = a[3].equals("1");
            Rig.later(() -> {
                WArmy target = WORLD.ENTITIES().armies.tryGet(army);
                if (target == null) {
                    throw new IllegalStateException("no world army " + army);
                }
                if (!World.regionAttack(WORLD.REGIONS().getByIndex(reg), target, war)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wgift": { // wgift <denari>: the faction screen's deal with the NPC, the player giving denari, accepted
            int credits = Integer.parseInt(a[1]);
            Rig.later(() -> {
                Deal d = new Deal();
                d.setFactionAndClear(npc());
                d.player.credits.set(credits);
                if (!d.canBeAccepted()) {
                    throw new IllegalStateException("the NPC refuses the gift");
                }
                if (!Diplomacy.dealAccept(d)) {
                    d.execute(true);
                }
            });
            return true;
        }
        case "wpeace": // wpeace: the faction screen's peace deal with the strongest NPC at war with the player, with the
            // denari it asks, accepted (SOS-46)
            Rig.later(() -> {
                FactionNPC f = null;
                for (FactionNPC ff : DIP.WAR().player()) {
                    if (f == null || AD.power().get(ff) > AD.power().get(f)) {
                        f = ff;
                    }
                }
                if (f == null) {
                    throw new IllegalStateException("the player is at war with no NPC");
                }
                Deal d = new Deal();
                d.setFactionAndClear(f);
                d.bools.PEACE.set(true);
                int asked = Math.max(0, (int) -d.valueCredits() + 1);
                d.player.credits.set(asked);
                if (!d.canBeAccepted()) {
                    throw new IllegalStateException("faction " + f.index() + " refuses peace for " + asked + " denari");
                }
                Rig.note("peace with faction " + f.index() + " for " + asked + " denari");
                if (!Diplomacy.dealAccept(d)) {
                    d.execute(true);
                }
            });
            return true;
        case "wproposal": { // wproposal <happiness>: the NPC's proposal message accepted (an empty deal; skipped without a request)
            double happiness = Double.parseDouble(a[1]);
            Rig.later(() -> {
                Deal d = new Deal();
                d.setFactionAndClear(npc());
                if (!Diplomacy.dealProposal(d, happiness)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wdecline": // wdecline: an NPC message declined (no effect without a request)
            Rig.later(() -> npc().request.expire());
            return true;
        case "wemissary": { // wemissary <type among the royal ones> <amount>: the emissary slider, on the NPC's king
            int type = Integer.parseInt(a[1]);
            int v = Integer.parseInt(a[2]);
            Rig.later(() -> {
                EmiTypeRoy t = FACTIONS.player().emissaries.roys.get(type);
                t.set(npc().king(), v);
            });
            return true;
        }
        case "wcourt": { // wcourt <row> <amount>: a row of the court window the game built (flatter, sabotage, assassinate)
            int row = Integer.parseInt(a[1]);
            int v = Integer.parseInt(a[2]);
            Rig.later(() -> {
                view.main.VIEW.world().UI.factions.open(npc());
                courtRows().get(row).set(v);
            });
            return true;
        }
        case "wcourtshow": { // wcourtshow: what the court window's rows show this PC's player
            Rig.later(() -> {
                view.main.VIEW.world().UI.factions.open(npc());
                StringBuilder shown = new StringBuilder("wcourtshow step ").append(Engine.step()).append(':');
                for (util.data.INT.INTE row : courtRows()) {
                    shown.append(' ').append(row.get());
                }
                Rig.note(shown.toString());
            });
            return true;
        }
        case "weventchoice": { // weventchoice <choice>: the current event's message, one choice
            int choice = Integer.parseInt(a[1]);
            Rig.later(() -> {
                EVENT_HANDLER h = GAME.EVENT();
                Event e = h.current();
                if (e == null || !Events.eventChoice(e, choice, h.occ(e))) {
                    throw new IllegalStateException("no current event, or no session");
                }
            });
            return true;
        }
        case "wraiderpay": // wraiderpay: the current raider's demand paid, with nothing asked (skipped without one)
            Rig.later(() -> {
                Raider r = currentRaider();
                if (r == null || !Events.raiderPay(r, 0, new int[TR.ALL().size()])) {
                    throw new IllegalStateException("no current raider, or no session");
                }
            });
            return true;
        case "wallyhelp": // wallyhelp: an ally's help against the current raider asked for
            Rig.later(() -> {
                Raider r = currentRaider();
                if (r == null || !Events.raiderAllyHelp(r)) {
                    throw new IllegalStateException("no current raider, or no session");
                }
            });
            return true;
        case "dealpropose": { // dealpropose <slot> none|peace|trade|pact|ally|cancel <give denari> <ask denari> [<goods>]: a
            // deal to the human in <slot> (SOS-72); <goods>: that many of the goods this city has most of to trade
            int slot = Integer.parseInt(a[1]);
            int treaty = treaty(a[2]);
            int give = Integer.parseInt(a[3]);
            int ask = Integer.parseInt(a[4]);
            int goods = a.length > 5 ? Integer.parseInt(a[5]) : 0;
            Rig.later(() -> {
                int[] pairs = goods == 0 ? new int[0] : new int[] {mostTradable().index(), goods};
                DealBook.Terms t = new DealBook.Terms(treaty, give, ask, pairs, new int[0]);
                String why = Engine.dealRefusal(slot, t);
                if (why != null) {
                    throw new IllegalStateException("deal refused: " + why);
                }
                Engine.dealPropose(slot, t);
                Rig.note("proposed to slot " + slot + ": treaty " + a[2] + ", gives " + give + " denari and "
                        + (goods == 0 ? "no goods" : goods + " " + TR.ALL().get(pairs[0]).name) + ", asks " + ask + " denari");
            });
            return true;
        }
        case "dealregions": { // dealregions <slot> give|ask <n>: a deal giving the human in <slot> n of this human's
            // regions, or asking n of theirs, each the first the rule allows (SOS-73)
            int slot = Integer.parseInt(a[1]);
            boolean give = a[2].equals("give");
            int n = Integer.parseInt(a[3]);
            Rig.later(() -> {
                int me = FACTIONS.player().index();
                int giver = give ? me : slot;
                int receiver = give ? slot : me;
                int[] chosen = new int[0];
                game.faction.Faction g = FACTIONS.getByIndex(giver);
                for (int i = 0; i < g.realm().regions() && chosen.length < n; i++) {
                    int r = g.realm().region(i).index();
                    if (Engine.dealRegionRefusal(giver, receiver, r, chosen) == null) {
                        chosen = java.util.Arrays.copyOf(chosen, chosen.length + 1);
                        chosen[chosen.length - 1] = r;
                    }
                }
                if (chosen.length < n) {
                    throw new IllegalStateException("only " + chosen.length + " of " + n + " regions can be given");
                }
                DealBook.Terms t = new DealBook.Terms(DealBook.NO_TREATY, 0, 0, new int[0], new int[0],
                        give ? chosen : new int[0], give ? new int[0] : chosen, DealBook.DEFAULT_TRIBUTE);
                String why = Engine.dealRefusal(slot, t);
                if (why != null) {
                    throw new IllegalStateException("deal refused: " + why);
                }
                Engine.dealPropose(slot, t);
                Rig.note("proposed to slot " + slot + ": " + (give ? "gives" : "asks") + " regions " + java.util.Arrays.toString(chosen));
            });
            return true;
        }
        case "dealvassal": { // dealvassal <slot> protector|vassal <percent>: proposes that this human becomes the overlord
            // (protector) or the vassal of the human in <slot>, with a yearly tribute of <percent> (SOS-73)
            int slot = Integer.parseInt(a[1]);
            int treaty = treaty(a[2]);
            int percent = Integer.parseInt(a[3]);
            Rig.later(() -> {
                DealBook.Terms t = new DealBook.Terms(treaty, 0, 0, new int[0], new int[0], new int[0], new int[0], percent);
                String why = Engine.dealRefusal(slot, t);
                if (why != null) {
                    throw new IllegalStateException("deal refused: " + why);
                }
                Engine.dealPropose(slot, t);
                Rig.note("proposed to slot " + slot + ": " + a[2] + " with tribute " + percent + "%");
            });
            return true;
        }
        case "dealanswer": { // dealanswer yes|no: answers the oldest open proposal made to this PC's human (SOS-72)
            boolean yes = a[1].equals("yes");
            Rig.later(() -> {
                int me = FACTIONS.player().index();
                for (DealBook.Proposal p : Engine.deals()) {
                    if (p.to() == me) {
                        String why = yes ? Engine.dealAcceptRefusal(p.id()) : null;
                        Rig.note("answers deal " + p.id() + " from slot " + p.from() + ": " + (yes ? "yes" : "no")
                                + (why == null ? "" : " (" + why + ")"));
                        Engine.dealAnswer(p.id(), yes);
                        return;
                    }
                }
                throw new IllegalStateException("no open proposal to slot " + me);
            });
            return true;
        }
        case "dealcancel": { // dealcancel <slot>: cancels every treaty with the human in <slot> at once (SOS-76)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> {
                String why = Engine.dealCancelRefusal(slot);
                if (why != null) {
                    throw new IllegalStateException("cancel refused: " + why);
                }
                Engine.dealCancel(slot);
                Rig.note("cancels every treaty with slot " + slot);
            });
            return true;
        }
        case "wsiege": // wsiege: notes each human's capital siege: since, days to the assault, Storm's refusal, and this human's sally (SOS-92)
            Rig.later(() -> Rig.note(siege()));
            return true;
        case "sally": // sally: this human sallies out of its besieged capital (SOS-92); refused when it can't
            Rig.later(() -> {
                String why = Engine.sallyRefusal();
                if (why != null) {
                    throw new IllegalStateException("sally refused: " + why);
                }
                Engine.sallyOut();
                Rig.note("sallies out");
            });
            return true;
        case "siegewait": { // siegewait <slot>: the siege of the human in <slot>'s capital began long enough ago that its
            // wait has passed, at its step on every copy (test tooling, SOS-92 B)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> {
                sosdet.game.cmd.Sieges.waitPassedForTest(slot);
                Rig.note("siege wait of slot " + slot + " passed");
            });
            return true;
        }
        case "wassault": // wassault: notes the assault running, the last one over and a throne awaiting terms (SOS-92 B, D)
            Rig.later(() -> {
                sosdet.Assault last = Engine.lastAssault();
                Rig.note("wassault step " + Engine.step() + ": spectating " + Engine.spectating() + " commanders " + Engine.commanderOf(120) + "," + Engine.commanderOf(121)
                        + " not commanded " + Engine.ordersNotCommanded() + " watch dropped " + Engine.watchedDropped()
                        + ": now " + Engine.assault() + "; last " + last + "; invading "
                        + settlement.main.SETT.INVADOR().invading() + (Engine.assault() != null ? "; " + sosdet.game.GameAssault.fight() : "")
                        + "; taken " + Engine.assaultTaken()
                        + (last != null && last.termsKind() >= 0 ? "; terms " + sosdet.game.siege.AssaultTerms.name(last.termsKind())
                                + " " + last.termsPercent() + "% credits " + last.termsCredits() + " people "
                                + last.termsPeople(sosdet.game.siege.AssaultTerms.MOVED) + " moved "
                                + last.termsPeople(sosdet.game.siege.AssaultTerms.KILLED) + " killed "
                                + last.termsPeople(sosdet.game.siege.AssaultTerms.FREED) + " freed; in the city "
                                + (last.termsKind() == sosdet.game.siege.AssaultTerms.ELIMINATE ? "none, it's gone"
                                        : java.util.Arrays.stream(sosdet.game.cmd.Sieges.peopleInCity(last.defender)).sum())
                                + "; attacker's mercy " + world.army.AD.stats().mercy().getD(FACTIONS.getByIndex(last.attacker))
                                + "; prisoners here " + prisonersHere() : ""));
            });
            return true;
        case "assaultnudge": // assaultnudge [battle]: forced desync of an assault: on this PC only, a soldier's injuries turn
            // fatal (SOS-92 G); with battle, only while a battle runs on the battle map
            boolean battleOnly = a.length > 1;
            Rig.later(() -> {
                if (battleOnly && (Engine.battle() == null || Engine.battle().awaiting())) {
                    Rig.note("assaultnudge: no battle at step " + Engine.step());
                    return;
                }
                for (settlement.entity.ENTITY e : settlement.main.SETT.ENTITIES().getAllEnts()) {
                    if (e instanceof settlement.entity.humanoid.Humanoid && !e.isRemoved()
                            && ((settlement.entity.humanoid.Humanoid) e).division() != null) {
                        settlement.stats.STATS.NEEDS().INJURIES.COUNT.indu().set(((settlement.entity.humanoid.Humanoid) e).indu(),
                                settlement.stats.STATS.NEEDS().INJURIES.COUNT.indu().max(((settlement.entity.humanoid.Humanoid) e).indu()));
                        Rig.note("assaultnudge at step " + Engine.step());
                        return;
                    }
                }
                Rig.note("assaultnudge: no soldier");
            });
            return true;
        case "assaultorders": { // assaultorders stop|centre: this human orders every invading division as a battle's UI would
            // (SOS-92): each stops, or marches to the city's centre; a division not yours stays as it was
            boolean stop = a[1].equals("stop");
            Rig.later(() -> {
                int n = 0;
                for (Div d : GAME.ARMIES().armies().get(1).divisions()) {
                    if (d.menNrOf() == 0) {
                        continue;
                    }
                    if (stop) {
                        d.order().task.set(new game.battle.thread.order.BattleOrderTask().stop(d));
                    } else {
                        int cx = settlement.main.SETT.PWIDTH / 2;
                        GAME.ARMIES().placer.deploy(d, cx - 64, cx + 64, settlement.main.SETT.PHEIGHT / 2, settlement.main.SETT.PHEIGHT / 2);
                    }
                    n++;
                }
                Rig.note("assault orders " + a[1] + ": " + n + " divisions");
            });
            return true;
        }
        case "wraidcapital": { // wraidcapital [men]: the raider whose army is nearest that size (600) invades this human's
                               // capital at once, as vanilla's debug "RAIDER appear cap", on every copy (test tooling, SOS-143)
            int men = a.length > 1 ? Integer.parseInt(a[1]) : 600;
            Rig.later(() -> {
                int i = sosdet.game.cmd.Events.raiderNearForTest(men);
                Rig.note("raid of the capital asked: raider " + i + ", " + GAME.raiders().ALL().get(i).army.men + " men");
                sosdet.game.cmd.Events.raidCapitalForTest(i);
            });
            return true;
        }
        case "wtech": // wtech: notes this human's tech points per currency (total, frozen, allocated, available) and each
                      // source of the total with a value, read between steps (SOS-142)
            Rig.later(() -> {
                StringBuilder b = new StringBuilder("tech of slot ").append(FACTIONS.player().index());
                for (game.faction.player.PTech.TechCurr c : FACTIONS.player().tech().currs()) {
                    b.append("; ").append(c.cu.bo.key).append(" total ").append(c.total()).append(" frozen ").append(c.frozen())
                            .append(" allocated ").append(c.allocated()).append(" available ").append(c.available()).append(" from");
                    for (game.boosting.Booster s : c.cu.bo.all()) {
                        double v = s.get(init.type.HCLASS_RACE.clP());
                        if (v != (s.isMul ? 1 : 0)) {
                            b.append(" [").append(s.info.name).append(s.isMul ? " x" : " +").append(v).append(']');
                        }
                    }
                }
                if (FACTIONS.player().index() != 0) { // what the header showed before SOS-142: slot 0's points objects
                    b.append("; slot 0's objects here:");
                    for (game.faction.player.PTech.TechCurr c : ((game.faction.player.Player) FACTIONS.getByIndex(0)).tech().currs()) {
                        b.append(' ').append(c.cu.bo.key).append(" available ").append(c.available()).append(" (allocated ")
                                .append(c.allocated()).append(" frozen ").append(c.frozen()).append(')');
                    }
                }
                Rig.note(b.toString());
            });
            return true;
        case "wassaultend": { // wassaultend <held|taken|retreat>: the running assault's invasion ends so, on every copy (test tooling, SOS-92 D)
            int outcome = java.util.List.of("held", "taken", "retreat").indexOf(a[1]);
            if (outcome < 0) {
                throw new IllegalArgumentException("wassaultend held|taken|retreat, not " + a[1]);
            }
            Rig.later(() -> {
                sosdet.game.cmd.Sieges.endForTest(outcome);
                Rig.note("assault end asked: " + a[1]);
            });
            return true;
        }
        case "wterms": { // wterms <sack|vassalage> <percent> [moved:killed:freed]: this human, the attacker, chooses what to
                         // take (SOS-92 D); the people are of the defender's largest race
            int kind = a[1].equals("sack") ? sosdet.game.siege.AssaultTerms.SACK : a[1].equals("eliminate") ? sosdet.game.siege.AssaultTerms.ELIMINATE
                    : sosdet.game.siege.AssaultTerms.VASSALAGE;
            int percent = Integer.parseInt(a[2]);
            Rig.later(() -> {
                int[] people = a.length > 3 ? termsPeople(a[3]) : sosdet.game.siege.AssaultTerms.NO_PEOPLE;
                String why = sosdet.game.cmd.Sieges.termsRefusal(kind, percent, people);
                if (why != null) {
                    throw new IllegalStateException("terms refused: " + why);
                }
                sosdet.game.cmd.Sieges.terms(kind, percent, people);
                Rig.note("terms chosen: " + a[1] + " " + percent + "% people " + (a.length > 3 ? a[3] : "none")
                        + "; in the city " + java.util.Arrays.stream(sosdet.game.cmd.Sieges.peopleInCity(Engine.assaultTaken().defender)).sum()
                        + "; prisoners here " + prisonersHere());
            });
            return true;
        }
        case "sallyother": // sallyother: this human sallies out once a world prompt asking another human is open (SOS-92)
            sallyAwaiting = true;
            return true;
        case "dealwar": { // dealwar <slot>: declares war on the human in <slot> at once (SOS-74)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> {
                String why = Engine.warRefusal(slot);
                if (why != null) {
                    throw new IllegalStateException("war refused: " + why);
                }
                Engine.declareWar(slot);
                Rig.note("declares war on slot " + slot);
            });
            return true;
        }
        case "allyanswer": // allyanswer join|out|none: how this player answers an ally's prompt (SOS-118)
            PromptAnswers.ally = a[1].equals("join") ? 1 : a[1].equals("out") ? 2 : 0;
            return true;
        case "wbowners": // wbowners: notes each commander's divisions, men and a boost in the battle (SOS-118)
            Rig.later(() -> Rig.note(sosdet.Hooks.battleOwnersLine()));
            return true;
        case "wbretreat": // wbretreat: the battle panel's retreat (SOS-118)
            Rig.later(() -> Rig.note("retreat " + sosdet.game.cmd.MapBattles.retreat()));
            return true;
        case "wnpcwar": { // wnpcwar <faction>: the NPC in that slot is at war with this player (SOS-119)
            int npc = Integer.parseInt(a[1]);
            Rig.later(() -> sosdet.game.cmd.Sieges.npcWarForTest(FACTIONS.player().index(), npc));
            return true;
        }
        case "wsally": // wsally: the invasion message's Attack on this human's oldest running invasion, as the player's click (SOS-145)
            Rig.later(() -> {
                for (int ref = 1; ref < 10_000; ref++) {
                    if (settlement.main.SETT.INVADOR().spec(ref) != null) {
                        Rig.note("sally asked against invasion " + ref + ": " + Hooks.invasionSally(ref));
                        return;
                    }
                }
                Rig.note("sally: no invasion runs in this city");
            });
            return true;
        case "wraidend": // wraidend: notes this PC's city's invasions, this human's raid and its state, the raiders
            // left and defeated, the treasury and the last messages: what a sally's end changes (SOS-149)
            Rig.later(() -> Rig.note(raidEnd()));
            return true;
        case "wgiveregion": { // wgiveregion <region>: that NPC or free region becomes this player's (test tooling, SOS-162)
            int region = Integer.parseInt(a[1]);
            Rig.later(() -> sosdet.game.cmd.Sieges.regionGiveForTest(FACTIONS.player().index(), region));
            return true;
        }
        case "wfrozen": { // wfrozen <slot>: notes the human in <slot>: frozen, its regions, armies and their tiles, its stances
            // that are not neutral, the transactions waiting for it, and what this player is refused against it (SOS-193)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> Rig.note(frozenProbe(slot)));
            return true;
        }
        case "wnpcvassal": { // wnpcvassal <faction>: the NPC in that slot becomes this player's vassal (test tooling, SOS-146)
            int npc = Integer.parseInt(a[1]);
            Rig.later(() -> sosdet.game.cmd.Sieges.npcVassalForTest(FACTIONS.player().index(), npc));
            return true;
        }
        case "wnpcstance": { // wnpcstance <slot> neutral|trade|pact|ally human|npc: this player and the NPC in <slot> (-N: the
            // N-th free NPC, see npcArg) get that stance, made by the human (as its accepted deal, with vanilla's betrayal) or by
            // the NPC (as its court cancels a treaty) (test tooling, SOS-227)
            int slot = Integer.parseInt(a[1]);
            int stance = java.util.Arrays.asList("neutral", "trade", "pact", "ally").indexOf(a[2]);
            if (stance < 0 || !(a[3].equals("human") || a[3].equals("npc"))) {
                throw new IllegalArgumentException("wnpcstance <slot> neutral|trade|pact|ally human|npc");
            }
            boolean byHuman = a[3].equals("human");
            Rig.later(() -> Diplomacy.npcStanceForTest(npcArg(slot), stance, byHuman));
            return true;
        }
        case "wdealnpc": { // wdealnpc <slot> war|cancel: the faction screen's deal with the NPC in <slot> (-N: the N-th free
            // NPC, see npcArg), Declare war or Cancel all agreements, accepted: the player's own command (SOS-227)
            int slot = Integer.parseInt(a[1]);
            boolean war = a[2].equals("war");
            if (!war && !a[2].equals("cancel")) {
                throw new IllegalArgumentException("wdealnpc <slot> war|cancel");
            }
            Rig.later(() -> {
                FactionNPC f = npcArg(slot);
                Deal d = new Deal();
                d.setFactionAndClear(f);
                (war ? d.bools.WAR : d.bools.CANCEL_ALL).set(true);
                if (!d.canBeAccepted()) {
                    throw new IllegalStateException("faction " + f.index() + " refuses the deal: " + a[2]);
                }
                if (!Diplomacy.dealAccept(d)) {
                    throw new IllegalStateException("no session");
                }
            });
            return true;
        }
        case "wtonpc": { // wtonpc <army> <slot> <dx> <dy>: the army stands that far from the first army of the NPC in <slot> (SOS-119)
            int army = Integer.parseInt(a[1]);
            int slot = Integer.parseInt(a[2]);
            int dx = Integer.parseInt(a[3]);
            int dy = Integer.parseInt(a[4]);
            Rig.later(() -> {
                for (int i = 0; i < WORLD.ENTITIES().armies.max(); i++) {
                    WArmy e = WORLD.ENTITIES().armies.tryGet(i);
                    if (e != null && e.faction() != null && e.faction().index() == slot && AD.men(null).get(e) > 0) {
                        sosdet.game.cmd.Sieges.teleportForTest(army(army), e.ctx() + dx, e.cty() + dy);
                        Rig.note("wtonpc: army " + e.armyIndex() + " of " + slot + ", men " + AD.men(null).get(e) + ", at " + e.ctx() + "," + e.cty());
                        return;
                    }
                }
                Rig.note("wtonpc: no army of " + slot);
            });
            return true;
        }
        case "wnpcs": { // wnpcs: notes the five strongest NPC armies: faction, men, power, tile, at war with this player (SOS-119)
            Rig.later(() -> {
                java.util.ArrayList<WArmy> all = new java.util.ArrayList<>();
                for (int i = 0; i < WORLD.ENTITIES().armies.max(); i++) {
                    WArmy e = WORLD.ENTITIES().armies.tryGet(i);
                    if (e != null && e.faction() != null && !(e.faction() instanceof game.faction.player.Player) && AD.men(null).get(e) > 0) {
                        all.add(e);
                    }
                }
                all.sort((x, y) -> Double.compare(AD.power().get(y), AD.power().get(x)));
                StringBuilder t = new StringBuilder("npc armies " + all.size() + ":");
                for (int i = 0; i < Math.min(5, all.size()); i++) {
                    WArmy e = all.get(i);
                    t.append(" [").append(e.armyIndex()).append(" faction ").append(e.faction().index()).append(" men ").append(AD.men(null).get(e))
                            .append(" power ").append(AD.power().get(e)).append(" at ").append(e.ctx()).append(",").append(e.cty())
                            .append(DIP.WAR().is(e.faction(), FACTIONS.player()) ? " war" : " peace").append(" ").append(e.state()).append("]");
                }
                Rig.note(t.toString());
            });
            return true;
        }
        case "wborder": { // wborder <tx> <ty>: every division this player may select moves there, as the battle map's order (SOS-119)
            int x = Integer.parseInt(a[1]) * init.constant.C.TILE_SIZE;
            int y = Integer.parseInt(a[2]) * init.constant.C.TILE_SIZE;
            Rig.later(() -> {
                int n = 0;
                for (game.battle.div.Div d : sosdet.game.OwnArmy.own().divisions()) {
                    if (d.menNrOf() > 0 && sosdet.game.OwnArmy.selectable(d)) {
                        game.GAME.ARMIES().placer.deploy(d, x, x + 12 * init.constant.C.TILE_SIZE, y + n * 3 * init.constant.C.TILE_SIZE,
                                y + n * 3 * init.constant.C.TILE_SIZE);
                        n++;
                    }
                }
                Rig.note("wborder: " + n + " divisions ordered");
            });
            return true;
        }
        case "wbspeed": { // wbspeed <speed>: the speed button, in a battle a vote (SOS-117)
            double speed = Double.parseDouble(a[1]);
            Rig.later(() -> game.GAME.SPEED.speedSet(speed));
            return true;
        }
        case "wteleport": { // wteleport <army> <slot> <dx> <dy>: the army stands at those tiles from the capital of the human in <slot>
            int army = Integer.parseInt(a[1]);
            int slot = Integer.parseInt(a[2]);
            int dx = Integer.parseInt(a[3]);
            int dy = Integer.parseInt(a[4]);
            Rig.later(() -> {
                Region cap = FACTIONS.getByIndex(slot).capitolRegion();
                sosdet.game.cmd.Sieges.teleportForTest(army(army), cap.cx() + dx, cap.cy() + dy);
                Rig.note("wteleport of army " + army + " to " + (cap.cx() + dx) + "," + (cap.cy() + dy));
            });
            return true;
        }
        case "npcbesiege": { // npcbesiege <slot>: the strongest NPC army goes to war with the human in <slot> and marches on its capital (SOS-92 F)
            int slot = Integer.parseInt(a[1]);
            Rig.later(() -> sosdet.game.cmd.Sieges.npcBesiegeForTest(slot));
            return true;
        }
        case "wbesiegehuman": { // wbesiegehuman <army> <slot> [capitol]: wbesiege on the human in <slot>'s region nearest the
            // army, one that isn't its capitol (or, with capitol, its capitol: refused, SOS-74)
            int army = Integer.parseInt(a[1]);
            int slot = Integer.parseInt(a[2]);
            boolean capitol = a.length > 3 && a[3].equals("capitol");
            Rig.later(() -> {
                WArmy w = army(army);
                Region best = null;
                long bestD = Long.MAX_VALUE;
                for (Region r : WORLD.REGIONS().active()) {
                    if (r.faction() == null || r.faction().index() != slot || r.capitol() != capitol) {
                        continue;
                    }
                    long dx = r.cx() - w.ctx();
                    long dy = r.cy() - w.cty();
                    if (dx * dx + dy * dy < bestD) {
                        bestD = dx * dx + dy * dy;
                        best = r;
                    }
                }
                if (best == null) {
                    throw new IllegalStateException("slot " + slot + " has no such region");
                }
                Rig.note("army " + army + " besieges region " + best.index() + " of slot " + slot + (capitol ? " (its capitol)" : ""));
                w.besiege(best);
            });
            return true;
        }
        case "tariff": { // tariff <slot> <percent>: sets this human's tariff on the human in <slot> at once (SOS-77)
            int slot = Integer.parseInt(a[1]);
            int percent = Integer.parseInt(a[2]);
            Rig.later(() -> {
                String why = Engine.tariffRefusal(slot, percent);
                if (why != null) {
                    throw new IllegalStateException("tariff refused: " + why);
                }
                Engine.setTariff(slot, percent);
                Rig.note("sets the tariff on slot " + slot + " to " + percent + "%");
            });
            return true;
        }
        case "wtradeinfo": // wtradeinfo: notes this city's goods for sale (amount at price), the goods it would buy below its
            // price cap, its trade partners with distance and toll, and the goods it owns (SOS-77: to pick an export one human has that another imports)
            Rig.later(() -> {
                game.faction.player.Player me = FACTIONS.player();
                StringBuilder b = new StringBuilder("trade of slot ").append(me.index()).append(": sells");
                for (init.trade.TRADABLE t : TR.ALL()) {
                    int n = me.seller(t).removeMax();
                    if (n > 0) {
                        b.append(' ').append(t.key()).append(':').append(n).append('@').append(me.seller(t).removePrice(1));
                    }
                }
                b.append("; buys");
                for (init.trade.TRADABLE t : TR.ALL()) {
                    if (me.buyer(t).buyPriority(1, 1) > 0) {
                        b.append(' ').append(t.key()).append("<").append(me.buyer(t).priceCapsI.get()).append(" min$")
                                .append(me.buyer(t).minMoney.get());
                    }
                }
                b.append("; partners");
                for (world.map.pathing.WRegFinder.RegDist p : world.region.RD.DIST().tradePartners(me)) {
                    if (p.reg.faction() != me && p.reg.faction() != null) {
                        b.append(' ').append(p.reg.faction().index()).append(" at ").append(p.distance).append(" toll ")
                                .append((int) game.faction.trade.TradeManager.toll(p.reg.faction(), me, p.distance));
                    }
                }
                b.append("; owns");
                for (init.trade.TRADABLE t : TR.ALL()) {
                    if (me.seller(t).playerOwned() > 0) {
                        b.append(' ').append(t.key()).append(':').append(me.seller(t).playerOwned());
                    }
                }
                Rig.note(b.toString());
            });
            return true;
        case "transfers": { // transfers <step>: notes the kept transfers made up to <step>: how many, a checksum, and
            // the last 3. Every copy past <step> notes the same (SOS-81)
            long upTo = Long.parseLong(a[1]);
            Rig.later(() -> {
                java.util.List<sosdet.txn.TransferLog.Transfer> out = new java.util.ArrayList<>();
                Engine.transfers(Math.max(0, Engine.lastTransfer() - sosdet.txn.TransferLog.CAPACITY), out);
                out.removeIf(t -> t.step() > upTo);
                long sum = 0;
                for (sosdet.txn.TransferLog.Transfer t : out) {
                    sum = 31 * sum + t.txnId() + t.human() * 7L + t.kind().ordinal() + t.goods() * 13L
                            + Double.doubleToLongBits(t.amount()) + t.price() + t.reason() * 17L + t.other();
                }
                StringBuilder b = new StringBuilder("transfers up to step ").append(upTo).append(": ").append(out.size())
                        .append(", checksum ").append(Long.toHexString(sum)).append(", last");
                for (int i = Math.max(0, out.size() - 3); i < out.size(); i++) {
                    sosdet.txn.TransferLog.Transfer t = out.get(i);
                    b.append(" [").append(t.step()).append(' ').append(t.human()).append(' ').append(t.kind()).append(' ')
                            .append(t.goods()).append(' ').append((long) t.amount()).append(' ').append(t.price()).append(' ')
                            .append(t.reason()).append(' ').append(t.other()).append(']');
                }
                Rig.note(b.toString());
            });
            return true;
        }
        case "rings": { // rings <step>: notes the applied entries and the army orders of the 600 steps up to <step>:
            // how many, a checksum, the kinds counted. Every copy past <step> notes the same (SOS-249)
            long upTo = Long.parseLong(a[1]);
            Rig.later(() -> {
                java.util.List<sosdet.Applied> applied = new java.util.ArrayList<>();
                Engine.applied(0, applied);
                applied.removeIf(e -> e.step() > upTo || e.step() <= upTo - 600);
                long sum = 0;
                java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
                for (sosdet.Applied e : applied) {
                    sum = 31 * sum + e.logSeq() + e.kind() * 7L + e.pc() * 13L + e.div() + e.command() * 17L + (e.skipped() ? 1 : 0);
                    kinds.merge((e.command() >= 0 ? Engine.commandName(e.command()) : Engine.aiKindName(e.kind()))
                            + (e.skipped() ? " skipped" : ""), 1, Integer::sum);
                }
                java.util.List<sosdet.ArmyOrder> orders = new java.util.ArrayList<>();
                Engine.armyOrders(0, orders);
                orders.removeIf(o -> o.step() > upTo || o.step() <= upTo - 600);
                long osum = 0;
                java.util.Map<String, Integer> okinds = new java.util.TreeMap<>();
                for (sosdet.ArmyOrder o : orders) {
                    osum = 31 * osum + o.step() + o.army() * 7L + o.faction() * 13L + o.kind().ordinal() + o.x() * 17L
                            + o.y() * 19L + o.target();
                    okinds.merge(o.kind().name(), 1, Integer::sum);
                }
                Rig.note("rings up to step " + upTo + ": applied " + applied.size() + ", checksum " + Long.toHexString(sum)
                        + " " + kinds + "; army orders " + orders.size() + ", checksum " + Long.toHexString(osum) + " " + okinds);
            });
            return true;
        }
        case "deals": { // deals: notes the open proposals, the latest answers, this human's treaties with each other
            // human and its treasury (a probe for the run log, SOS-72)
            Rig.later(() -> {
                StringBuilder b = new StringBuilder("deals at second ").append((int) game.time.TIME.currentSecond()).append(": open");
                for (DealBook.Proposal p : Engine.deals()) {
                    b.append(" [").append(p.id()).append(' ').append(p.from()).append('>').append(p.to()).append(" treaty ")
                            .append(p.terms().treaty).append(" expires ").append(p.expires()).append(']');
                }
                b.append("; answers");
                for (DealBook.Answer x : Engine.dealAnswers()) {
                    b.append(" [").append(x.id()).append(' ').append(x.outcome()).append(']');
                }
                game.faction.player.Player me = FACTIONS.player();
                b.append("; slot ").append(me.index()).append(" treasury ").append((long) me.credits().credits());
                b.append(" regions ").append(me.realm().regions());
                game.faction.Faction lord = DIP.overlord(me);
                if (lord != null) {
                    b.append(" vassal of ").append(lord.index()).append(" at ").append(Engine.tributePercent(me.index(), lord.index())).append('%');
                }
                for (int h : Hooks.humanSlots()) {
                    if (h != me.index()) {
                        b.append("; with ").append(h).append(' ').append(DIP.get(me, FACTIONS.getByIndex(h)).key());
                        b.append(" tariff ").append(Engine.tariff(me.index(), h)).append('/').append(Engine.tariff(h, me.index()))
                                .append(" revenue ").append(Engine.tariffRevenue(me.index(), h, false));
                        b.append(" reaches ").append(Engine.tradeReaches(h)); // SOS-134
                        long[] sold = new long[2], bought = new long[2]; // SOS-135: all time, every tradable: items, denari
                        for (int t = 0; t < init.trade.TR.ALL().size(); t++) {
                            for (int w = 0; w < 2; w++) {
                                sold[w] += Engine.traded(me.index(), h, t, sosdet.game.deal.TradeTally.ALL_TIME, w == 1);
                                bought[w] += Engine.traded(h, me.index(), t, sosdet.game.deal.TradeTally.ALL_TIME, w == 1);
                            }
                        }
                        b.append(" sold ").append(sold[0]).append(" for ").append(sold[1]).append(" bought ")
                                .append(bought[0]).append(" for ").append(bought[1]);
                    }
                }
                Rig.note(b.toString());
            });
            return true;
        }
        default:
            return false;
        }
    }

    private static int treaty(String name) {
        switch (name) {
        case "none":
            return DealBook.NO_TREATY;
        case "peace":
            return DealBook.PEACE;
        case "trade":
            return DealBook.TRADE;
        case "pact":
            return DealBook.PACT;
        case "ally":
            return DealBook.ALLY;
        case "cancel":
            return DealBook.CANCEL_ALL;
        case "protector":
            return DealBook.PROTECTOR;
        case "vassal":
            return DealBook.VASSAL;
        default:
            throw new IllegalArgumentException("no treaty " + name);
        }
    }

    /** The goods this PC's city has most of to trade. */
    private static init.trade.TRADABLE mostTradable() {
        init.trade.TRADABLE best = null;
        for (init.trade.TRADABLE t : TR.ALL()) {
            if (best == null || FACTIONS.player().res().getAvailable(t) > FACTIONS.player().res().getAvailable(best)) {
                best = t;
            }
        }
        return best;
    }

    /** The player's credits by kind: in and out today, then yesterday; kinds with no flow are left out. */
    private static String credits() {
        game.faction.player.Player p = FACTIONS.player();
        StringBuilder b = new StringBuilder("credits slot ").append(p.index()).append(" treasury ")
                .append((long) p.credits().getD()).append(" | kind: in/out today, in/out yesterday");
        for (game.faction.player.PCredits.CredHistory h : p.credits().all()) {
            if (h.IN.get(0) == 0 && h.OUT.get(0) == 0 && h.IN.get(1) == 0 && h.OUT.get(1) == 0) {
                continue;
            }
            b.append(" | ").append(h.type).append(": ").append(h.IN.get(0)).append('/').append(h.OUT.get(0)).append(", ")
                    .append(h.IN.get(1)).append('/').append(h.OUT.get(1));
        }
        return b.toString();
    }

    /** The player's state in one line: what an agent player reads before it acts. */
    /** Each human's capital siege (SOS-92), and whether a goods deal with each could go now. */
    private static String siege() {
        StringBuilder b = new StringBuilder("siege:");
        for (int slot : Hooks.humanSlots()) {
            Region cap = FACTIONS.getByIndex(slot).capitolRegion();
            b.append(" slot ").append(slot).append(" since ").append(Engine.besiegedSince(slot)).append(" assault in ")
                    .append(Engine.assaultInDays(slot)).append(" days, storm: ")
                    .append(cap == null ? "no capital" : sosdet.game.cmd.Sieges.stormRefusal(cap));
            if (slot != FACTIONS.player().index()) {
                DealBook.Terms goods = new DealBook.Terms(DealBook.NO_TREATY, 0, 0, new int[] {0, 1}, new int[0]);
                b.append(", a goods deal: ").append(Engine.dealRefusal(slot, goods));
            }
            b.append(';');
        }
        return b.append(" sally: ").append(Engine.sallyRefusal()).append(", prompt open: ")
                .append(Hooks.worldPrompt() == null ? "none" : Hooks.worldPrompt().getClass().getSimpleName()).toString();
    }

    private static String status() {
        game.faction.player.Player p = FACTIONS.player();
        StringBuilder b = new StringBuilder("status slot ").append(p.index())
                .append(" credits ").append((long) p.credits().getD());
        Region cap = p.capitolRegion();
        b.append(" capital ").append(cap == null ? "none" : cap.index() + " at " + cap.cx() + "," + cap.cy());
        b.append(" regions ").append(p.realm().regions()).append(" [");
        for (int i = 0; i < p.realm().regions(); i++) {
            b.append(i == 0 ? "" : " ").append(p.realm().region(i).index());
        }
        b.append("] armies [");
        for (int i = 0; i < p.armies().all().size(); i++) {
            WArmy w = p.armies().all().get(i);
            b.append(i == 0 ? "" : "; ").append(i).append(": world ").append(w.armyIndex()).append(" at ").append(w.ctx())
                    .append(",").append(w.cty()).append(" men ").append(AD.men(null).get(w)).append(" power ")
                    .append((long) AD.power().get(w)).append(" ").append(w.state().name(w));
        }
        b.append("] wars [");
        boolean first = true;
        for (FactionNPC f : DIP.WAR().player()) {
            b.append(first ? "" : " ").append(f.index());
            first = false;
        }
        for (int slot : Hooks.humanSlots()) { // another human, at war through an ally or a vassal (PT2)
            if (slot != p.index() && DIP.get(p, FACTIONS.getByIndex(slot)) == DIP.WAR()) {
                b.append(first ? "" : " ").append("human").append(slot);
                first = false;
            }
        }
        return b.append("]").toString();
    }

    private static WArmy army(int i) {
        int n = FACTIONS.player().armies().all().size();
        if (n == 0) {
            throw new IllegalStateException("the player has no world army");
        }
        return FACTIONS.player().armies().all().get(i < 0 ? n + i : i);
    }

    /** An army panel's selection of one division. */
    private static boolean[] selected(WArmy w, int div) {
        if (div >= w.divs().size()) {
            throw new IllegalStateException("the army has no division " + div);
        }
        boolean[] s = new boolean[w.divs().size()];
        s[div] = true;
        return s;
    }

    private static WDivRegional regional(int army) {
        WArmy w = army(army);
        for (int i = 0; i < w.divs().size(); i++) {
            ADDiv d = w.divs().get(i);
            if (d instanceof WDivRegional) {
                return (WDivRegional) d;
            }
        }
        throw new IllegalStateException("the army has no regional division");
    }

    private static Div cityDiv(int i) {
        return GAME.ARMIES().player().divisions().get(i);
    }

    private static Region capital() {
        Region reg = FACTIONS.player().capitolRegion();
        if (reg == null) {
            throw new IllegalStateException("the player has no capital");
        }
        return reg;
    }

    /**
     * An NPC's relations with each human, each read as that human between steps (SOS-46 M3). "stored" (the sum of the
     * opinion's stored values) and "dealings" (gifts and extortion) are world state, the same on every PC; "opinion" and
     * "trust" add values this PC computes live, so they may differ between PCs.
     */
    private static String relations(FactionNPC f) {
        StringBuilder b = new StringBuilder("relations npc ").append(f.index()).append(" king ").append(f.court().king().roy().name()); // the king: a new one starts with fresh opinions
        Royalty king = f.court().king().roy();
        for (int slot : Hooks.humanSlots()) {
            int before = Engine.asHuman(slot);
            try {
                double stored = 0;
                double dealings = 0;
                StringBuilder parts = new StringBuilder(); // each stored entry by name
                for (SuperSpecImp<Royalty> s : ROPINION.BOOST().imps()) {
                    stored += s.value.getD(king);
                    if (s.value.getD(king) != 0) {
                        parts.append(' ').append(s.key).append('=').append(String.format(java.util.Locale.ROOT, "%.4f", s.value.getD(king)));
                    }
                    if (s.key.equals("DEALINGS")) {
                        dealings = s.value.getD(king);
                    }
                }
                b.append(" | human ").append(slot).append(" stance ").append(DIP.get(f, FACTIONS.getByIndex(slot)).key())
                        .append(String.format(java.util.Locale.ROOT, " stored %.6f dealings %.6f opinion %.3f trust %.3f", stored,
                                dealings, ROPINION.get(f), ROPINION.trust().get(f))).append(" [").append(parts).append(" ]");
            } finally {
                Engine.asHuman(before);
            }
        }
        return b.toString();
    }

    /**
     * Each human's event timers and raid, each read as that human between steps (SOS-46 M4): the war timer (it grows
     * while the human is at peace), the warner (an NPC slot, or -1), the rebellion timer and realm cursor (below the
     * human's region count), the raider raiding it (or none) and its raid timer. All are world state, the same on every PC.
     */
    private static String raidEnd() {
        StringBuilder b = new StringBuilder("raidend invading ").append(settlement.main.SETT.INVADOR().invading());
        for (int ref = 1; ref < 10_000; ref++) {
            settlement.battle.invasion.InvasionSpec spec = settlement.main.SETT.INVADOR().spec(ref);
            if (spec != null) {
                b.append(" | invasion ").append(ref).append(" canBeAttacked ").append(field(spec, "canBeAttacked"));
            }
        }
        RaidingCurrent raid = (RaidingCurrent) patched(GAME.raiders(), "current");
        Raider raider = raid.current();
        b.append(" | raid ").append(raider == null ? "none" : raider.name).append(" state ").append(field(raid, "state"));
        int defeated = 0;
        for (int i = 0; i < GAME.raiders().ALL().size(); i++) {
            if (GAME.raiders().ALL().get(i).defeated) {
                defeated++;
            }
        }
        b.append(" | raiders active ").append(GAME.raiders().active().size()).append(" defeated ").append(defeated);
        b.append(" | treasury ").append((long) FACTIONS.player().credits().getD());
        b.append(" | messages");
        snake2d.util.sets.LIST<?> all = (snake2d.util.sets.LIST<?>) field(view.main.VIEW.messages(), "all");
        for (int i = Math.max(0, all.size() - 4); i < all.size(); i++) {
            b.append(' ').append(all.get(i).getClass().getSimpleName());
        }
        return b.toString();
    }

    /** A private field's value, for a probe's note: test tooling only. */
    private static Object field(Object target, String name) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: no " + target.getClass().getSimpleName() + "." + name, e);
        }
    }

    private static String events() {
        StringBuilder b = new StringBuilder("events");
        Object dip = GAME.events().world.dip;
        Object rebellion = GAME.events().rebellion;
        for (int slot : Hooks.humanSlots()) {
            int before = Engine.asHuman(slot);
            try {
                int k = Hooks.humanIndex();
                Raider raider = ((RaidingCurrent) patched(GAME.raiders(), "current")).current();
                b.append(" | human ").append(slot).append(String.format(java.util.Locale.ROOT,
                        " warCount %.3f warner %d rebellion %.1f ri %d regions %d raid %s raidTimer %.1f",
                        (Double) patched(dip, "sosdetWarCount", k), (Integer) patched(dip, "sosdetWarner", k),
                        (Double) patched(rebellion, "sosdetTimer", k), (Integer) patched(rebellion, "sosdetRi", k),
                        FACTIONS.player().realm().regions(), raider == null ? "none" : raider.name,
                        (Double) patched(GAME.raiders(), "sosdetRaidTimer", k)));
            } finally {
                Engine.asHuman(before);
            }
        }
        return b.toString();
    }

    private static String war() {
        StringBuilder b = new StringBuilder("war");
        Object dip = GAME.events().world.dip;
        for (int slot : Hooks.humanSlots()) {
            int before = Engine.asHuman(slot);
            try {
                b.append(" | human ").append(slot).append(String.format(java.util.Locale.ROOT, " warCount %.3f potential",
                        (Double) patched(dip, "sosdetWarCount", Hooks.humanIndex())));
                for (FactionNPC f : DIP.WAR_PLAYER().potential()) {
                    b.append(String.format(java.util.Locale.ROOT, " %d(%.3f)", f.index(), ROPINION.trust().get(f)));
                }
            } finally {
                Engine.asHuman(before);
            }
        }
        return b.toString();
    }

    /** A patch-added public method, with int arguments (the rig, like the engine, compiles against the vanilla jar). */
    /** The raider raiding this PC's human: its own slot of the raid (SOS-46 M4), not slot 0's field (PT5). */
    private static Raider currentRaider() {
        return ((RaidingCurrent) patched(GAME.raiders(), "current")).current();
    }

    private static Object patched(Object target, String name, int... args) {
        Class<?>[] types = new Class<?>[args.length];
        Object[] values = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = int.class;
            values[i] = args[i];
        }
        try {
            return target.getClass().getMethod(name, types).invoke(target, values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: no " + target.getClass().getSimpleName() + "." + name + " in this build", e);
        }
    }

    /** {@code moved:killed:freed} of the largest race in the city of the throne this human took, as terms' flat counts. */
    private static int[] termsPeople(String split) {
        int[] in = sosdet.game.cmd.Sieges.peopleInCity(Engine.assaultTaken().defender);
        int largest = 0;
        for (int r = 0; r < in.length; r++) {
            if (in[r] > in[largest]) {
                largest = r;
            }
        }
        int[] people = new int[in.length * sosdet.game.siege.AssaultTerms.FATES];
        String[] counts = split.split(":");
        for (int f = 0; f < counts.length; f++) {
            people[largest * sosdet.game.siege.AssaultTerms.FATES + f] = Integer.parseInt(counts[f]);
        }
        return people;
    }

    private static int prisonersHere() {
        int n = 0;
        for (int r = 0; r < RACES.all().size(); r++) {
            n += STATS.POP().pop(RACES.all().get(r), init.type.HTYPES.PRISONER());
        }
        return n;
    }

    private static FactionNPC npcAt(int slot) {
        if (slot < 0 || slot >= FACTIONS.MAX() || !(FACTIONS.getByIndex(slot) instanceof FactionNPC)) {
            throw new IllegalArgumentException("slot " + slot + " is no NPC");
        }
        return (FactionNPC) FACTIONS.getByIndex(slot);
    }

    /**
     * The NPC in {@code slot}, or for -N the N-th free NPC: active, nobody's vassal or overlord, and neutral to every
     * human when first asked. Each -N is picked once and kept, so a script's later steps reach the same NPC; a script asks
     * for every -N it uses first, while they are all still free (SOS-227).
     */
    private static FactionNPC npcArg(int slot) {
        if (slot >= 0) {
            return npcAt(slot);
        }
        FactionNPC kept = freePicks.get(slot);
        if (kept != null) {
            return kept;
        }
        int n = -slot;
        for (int i = 0; i < FACTIONS.NPCs().size(); i++) { // by index: no shared iterator under DIP's lists (SOS-46 PT1)
            FactionNPC f = FACTIONS.NPCs().get(i);
            if (!f.isActive() || DIP.overlord(f) != null || !DIP.VASSAL().all(f).isEmpty()) {
                continue;
            }
            boolean neutral = true;
            for (int h : Hooks.humanSlots()) {
                neutral &= DIP.get(f, FACTIONS.getByIndex(h)) == DIP.NEUTRAL();
            }
            if (neutral && --n == 0) {
                freePicks.put(slot, f);
                return f;
            }
        }
        throw new IllegalStateException("fewer than " + -slot + " free NPC factions");
    }

    private static FactionNPC npc() {
        for (FactionNPC f : FACTIONS.NPCs()) {
            if (f.isActive()) {
                return f;
            }
        }
        throw new IllegalStateException("no active NPC faction");
    }

    /** The court window's emissary rows, in the window the game built, so they act as a player's clicks do. */
    private static java.util.List<util.data.INT.INTE> courtRows() {
        Object detail = field(view.world.ui.faction.UIFactions.class, "detail", view.main.VIEW.world().UI.factions);
        Object sw = field(detail.getClass(), "sw", detail);
        java.util.List<util.data.INT.INTE> rows = new java.util.ArrayList<>();
        courtRows(((snake2d.util.gui.clickable.CLICKABLE.ClickSwitch) sw).current(), rows);
        if (rows.size() != 3) {
            throw new IllegalStateException("SOSDET rig: the court has " + rows.size() + " emissary rows, not 3");
        }
        return rows;
    }

    private static void courtRows(Object o, java.util.List<util.data.INT.INTE> found) {
        if (o instanceof util.gui.misc.GInputInt) {
            found.add((util.data.INT.INTE) field(util.gui.misc.GInputInt.class, "in", o));
        } else if (o instanceof snake2d.util.gui.GuiSection) {
            Object list = field(snake2d.util.gui.GuiSection.class, "renderables", o);
            for (Object r : (snake2d.util.sets.LIST<?>) list) {
                courtRows(r, found);
            }
        }
    }

    private static Object field(Class<?> owner, String name, Object o) {
        try {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: no field " + owner.getName() + "." + name, e);
        }
    }

    /** {@code wprod} (SOS-102): per goods with any producer, its net rate and the sources counted, read-only. */
    private static String production() {
        StringBuilder s = new StringBuilder("wprod step ").append(Engine.step()).append(':');
        int shown = 0;
        for (init.resources.RESOURCE res : init.resources.RESOURCES.ALL()) {
            double net = 0;
            int counted = 0;
            for (settlement.room.industry.module.RoomProduction.Source src : settlement.main.SETT.ROOMS().PROD.producers(res)) {
                double am = src.am();
                if (am != 0) {
                    counted++;
                    net += am;
                }
            }
            for (settlement.room.industry.module.RoomProduction.Source src : settlement.main.SETT.ROOMS().PROD.consumers(res)) {
                double am = src.am();
                if (am != 0) {
                    counted++;
                    net -= am;
                }
            }
            if (counted == 0) {
                continue;
            }
            s.append(' ').append(res.key).append(String.format(java.util.Locale.ROOT, " %.1f (%d)", net, counted));
            if (++shown == 8) {
                break;
            }
        }
        return s.toString();
    }

    /** {@code wevents}. */
    /** The first NPC's king's weight for each religion, read as the UI reads it and as the world part reads it: only the first may differ per PC. */
    private static String conversionWeights() {
        settlement.stats.Induvidual king = FACTIONS.NPCs().get(0).court().king().roy().induvidual;
        StringBuilder live = new StringBuilder();
        StringBuilder world = new StringBuilder();
        try {
            java.lang.reflect.Method session = Engine.class.getDeclaredMethod("session");
            session.setAccessible(true);
            Object s = session.invoke(null);
            java.lang.reflect.Field part = s.getClass().getDeclaredField("part");
            part.setAccessible(true);
            int was = part.getInt(s);
            for (init.religion.Religion r : init.religion.RELIGIONS.ALL()) {
                part.setInt(s, was);
                live.append(' ').append(String.format(java.util.Locale.ROOT, "%.4f", r.conversionCity.get(king)));
                part.setInt(s, sosdet.game.StepParts.WORLD_PART);
                world.append(' ').append(String.format(java.util.Locale.ROOT, "%.4f", r.conversionCity.get(king)));
            }
            part.setInt(s, was);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: wconv needs Engine.session, Session.part", e);
        }
        return "wconv live" + live + " world" + world;
    }

    /** Whether a cached distance follows a moved capital, and whether the battle table reaches a battle's draw. */
    private static String staleProbe() {
        try {
            java.lang.reflect.Field cache = RD.DIST().getClass().getDeclaredField("dists");
            cache.setAccessible(true);
            int[] cached = ((int[][]) cache.get(RD.DIST()))[Hooks.humanIndex()];
            FactionNPC f = null;
            for (int i = 0; i < FACTIONS.NPCs().size() && f == null; i++) {
                FactionNPC n = FACTIONS.NPCs().get(i);
                if (n.isActive() && n.realm().regions() >= 2 && cached[n.index()] != -1) {
                    f = n;
                }
            }
            if (f == null) {
                return "wstale: no NPC with two regions and a cached distance yet";
            }
            java.lang.reflect.Field capitol = world.region.Realm.class.getDeclaredField("capitolI");
            capitol.setAccessible(true);
            short real = capitol.getShort(f.realm());
            Region other = f.realm().region(0) == f.capitolRegion() ? f.realm().region(1) : f.realm().region(0);
            int before = RD.DIST().capitolDist(f);
            capitol.setShort(f.realm(), (short) other.index());
            int moved = RD.DIST().capitolDist(f);
            snake2d.pathing.PathTile path = WORLD.PATH().path(FACTIONS.player().cx(), FACTIONS.player().cy(), f.cx(), f.cy(),
                    world.map.pathing.WRegFinder.Treaty.DUMMY);
            int truth = path == null ? 0 : (int) path.getValue();
            capitol.setShort(f.realm(), real);
            Class<?> rnd = Class.forName("world.battle.Rnd");
            java.lang.reflect.Field table = rnd.getDeclaredField("rnds");
            java.lang.reflect.Field at = rnd.getDeclaredField("ri");
            table.setAccessible(true);
            at.setAccessible(true);
            int[] rnds = (int[]) table.get(null);
            int[] kept = rnds.clone();
            int keptAt = at.getInt(null);
            java.util.Arrays.fill(rnds, 7654321);
            at.setInt(null, 0);
            java.lang.reflect.Method draw = rnd.getDeclaredMethod("i");
            draw.setAccessible(true);
            int drawn = (Integer) draw.invoke(null);
            System.arraycopy(kept, 0, rnds, 0, rnds.length);
            at.setInt(null, keptAt);
            return "wstale " + f.name + " dist " + before + " after the move " + moved + " truth " + truth
                    + "; battle draw " + (drawn == 7654321 ? "came from the table" : "did not use the table");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: wstale needs Realm.capitolI, Rnd.rnds, ri and i", e);
        }
    }

    private static String rollEvent(String key) {
        game.event.engine.Event e = sosdet.game.cmd.Events.byKey(key);
        if (e == null) {
            return "wglobal: no event " + key;
        }
        boolean can = GAME.EVENT().can(e);
        boolean rolled = GAME.EVENT().trySet(e);
        boolean forced = !rolled && Hooks.globalEventRolled(e, key); // a new city may not meet its conditions
        return "wglobal " + key + " can " + can + " rolled " + rolled + " forced " + forced + " at step " + Engine.step();
    }

    private static String firedEvents() {
        StringBuilder s = new StringBuilder("wfired step ").append(Engine.step());
        snake2d.util.sets.LIST<game.event.engine.Event> all = sosdet.game.cmd.Events.all();
        for (int i = 0; i < all.size(); i++) {
            int n = GAME.EVENT().occ(all.get(i));
            if (n > 0) {
                s.append(' ').append(all.get(i).key).append(':').append(n);
            }
        }
        game.event.engine.Event now = GAME.EVENT().current();
        return s.append(" current ").append(now == null ? "none" : now.key).toString();
    }

    /** {@code wstock}. */
    private static String npcStock(int index) {
        game.faction.npc.FactionNPC f = (game.faction.npc.FactionNPC) FACTIONS.getByIndex(index);
        StringBuilder s = new StringBuilder("wstock step ").append(Engine.step()).append(' ').append(f.name)
                .append(" workforce ").append(Double.toHexString(f.stockpile.workforce()));
        for (init.trade.TRADABLE t : init.trade.TR.ALL()) {
            game.faction.npc.stockpile.NPCRes r = f.res(t);
            s.append(" | good ").append(t.index()).append(' ').append(Double.toHexString(r.amount())).append(' ')
                    .append(Double.toHexString(r.rate())).append(' ').append(Double.toHexString(r.rateTot()));
        }
        for (settlement.recipe.Recipe r : settlement.main.SETT.RECIPES().all()) {
            s.append(" | recipe ").append(r.index).append(' ').append(Double.toHexString(r.bo.get(f)));
            for (game.boosting.Booster b : r.bo.all()) {
                s.append(" [").append(b.getClass().getSimpleName()).append(' ').append(Double.toHexString(b.get(f))).append(']');
            }
        }
        return s.toString();
    }

    /** {@code wmap}: one row per line; {@code #} mountain, {@code ~} big water, {@code f} forest, {@code .} land, upper case or {@code *} with no edge out. */
    private static String tileMap(int x1, int y1, int x2, int y2) {
        StringBuilder s = new StringBuilder("wmap ").append(x1).append(',').append(y1).append(" to ").append(x2).append(',').append(y2);
        for (int y = y1; y <= y2; y++) {
            s.append(" | ").append(y).append(' ');
            for (int x = x1; x <= x2; x++) {
                int edges = 0;
                for (snake2d.util.datatypes.DIR d : snake2d.util.datatypes.DIR.ALL) {
                    if (world.WORLD.PATH().map.can(x, y, d)) {
                        edges++;
                    }
                }
                char c = world.WORLD.WATER().isBig.is(x, y) ? '~' : world.WORLD.MOUNTAIN().coversTile(x, y) ? '#'
                        : world.WORLD.FOREST().amount.get(x, y) == 1.0 ? 'f' : '.';
                s.append(edges == 0 ? (c == '.' ? '*' : Character.toUpperCase(c)) : c);
            }
        }
        s.append(" || edges");
        for (int y = y1; y <= y2; y++) {
            s.append(" | ").append(y).append(' ');
            for (int x = x1; x <= x2; x++) {
                int edges = 0;
                for (snake2d.util.datatypes.DIR d : snake2d.util.datatypes.DIR.ALL) {
                    if (world.WORLD.PATH().map.can(x, y, d)) {
                        edges++;
                    }
                }
                s.append(edges);
            }
        }
        return s.toString();
    }

    /** {@code wroutes} (SOS-120). */
    private static String humanRoutes() {
        StringBuilder s = new StringBuilder("wroutes step ").append(Engine.step()).append(':');
        for (game.faction.Faction f : FACTIONS.active()) {
            if (f.capitolRegion() != null) {
                s.append(" | ").append(f.index()).append(' ').append(f.name).append(" at ").append(f.capitolRegion().cx())
                        .append(',').append(f.capitolRegion().cy());
            }
        }
        int[] hs = Hooks.humanSlots();
        for (int i = 0; i < hs.length; i++) {
            for (int j = i + 1; j < hs.length; j++) {
                world.map.regions.Region a = FACTIONS.getByIndex(hs[i]).capitolRegion();
                world.map.regions.Region b = FACTIONS.getByIndex(hs[j]).capitolRegion();
                if (a == null || b == null) {
                    continue;
                }
                s.append(" || ").append(FACTIONS.getByIndex(hs[i]).name).append(" to ").append(FACTIONS.getByIndex(hs[j]).name)
                        .append(String.format(java.util.Locale.ROOT, ": %.1f tiles", Math.hypot(a.cx() - b.cx(), a.cy() - b.cy())));
                snake2d.pathing.PathTile t = world.WORLD.PATH().path(a.cx(), a.cy(), b.cx(), b.cy(),
                        world.map.pathing.WRegFinder.Treaty.DUMMY);
                if (t == null) {
                    s.append(", no path");
                    continue;
                }
                s.append(", cost ").append((int) t.getValue());
                StringBuilder way = new StringBuilder();
                StringBuilder land = new StringBuilder();
                String last = "";
                int n = 0;
                for (snake2d.pathing.PathTile p = t; p != null; p = p.getParent()) {
                    if (n++ % 5 == 0) {
                        way.append(' ').append(p.x()).append(',').append(p.y());
                    }
                    world.map.regions.Region r = world.WORLD.REGIONS().map.get(p.x(), p.y());
                    String here = r == null ? "none" : r.faction() == null ? "unclaimed" : r.faction().name.toString();
                    if (!here.equals(last)) {
                        land.append(land.length() == 0 ? "" : ">").append(here);
                        last = here;
                    }
                }
                s.append(", ").append(n).append(" path tiles, land ").append(land).append(", way").append(way);
                final world.map.regions.Region target = b;
                world.map.pathing.WRegSel to = new world.map.pathing.WRegSel() {
                    @Override
                    public boolean is(world.map.regions.Region r) {
                        return r == target;
                    }
                };
                world.map.pathing.WRegFinder.RegDist strict;
                try { // a patched member: the rig compiles against the vanilla jar
                    strict = world.WORLD.PATH().regFinder.single(a.cx(), a.cy(), (world.map.pathing.WRegFinder.Treaty)
                            world.map.pathing.WRegFinder.Treaty.class.getField("FACTION_REACHABLE_HUMAN_TRADE").get(null), to);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("SOSDET rig: wroutes", e);
                }
                s.append(", market walk ").append(strict == null ? "stops" : "reaches, " + strict.distance);
            }
        }
        return s.toString();
    }

    /** {@code wtrade} (SOS-101): per human, its stance with each other human and the factions its traders reach. */
    private static String tradeRoutes() {
        StringBuilder s = new StringBuilder("wtrade step ").append(Engine.step()).append(':');
        for (int h : Hooks.humanSlots()) {
            int before = Engine.asHuman(h);
            try {
                game.faction.Faction me = FACTIONS.getByIndex(h);
                s.append(" | slot ").append(h).append(' ').append(me.name).append(" capital ")
                        .append(me.capitolRegion() == null ? "none" : me.capitolRegion().info.name()).append(" regions ")
                        .append(me.realm().regions());
                for (int o : Hooks.humanSlots()) {
                    if (o != h) {
                        game.faction.diplomacy.DipStance st = game.faction.diplomacy.DIP.get(me, FACTIONS.getByIndex(o));
                        s.append("; with slot ").append(o).append(' ').append(st.key()).append(st.trades ? " (trades)" : "");
                    }
                }
                s.append("; reaches");
                if (me.capitolRegion() != null) {
                    for (world.map.pathing.WRegFinder.RegDist d : RD.DIST().tradePartners(me)) {
                        if (d.reg.faction() != null && d.reg.faction() != me) {
                            s.append(' ').append(d.reg.faction().name).append("@" + d.distance);
                        }
                    }
                }
            } finally {
                Engine.asHuman(before);
            }
        }
        return s.toString();
    }

    private static String caravans() {
        StringBuilder s = new StringBuilder("wcaravans step ").append(Engine.step()).append(" updateI ")
                .append(GAME.updateI()).append(" player slot ").append(FACTIONS.player().index()).append(" capital ")
                .append(FACTIONS.player().capitolRegion() == null ? -1 : FACTIONS.player().capitolRegion().index());
        int all = 0;
        int[] to = new int[FACTIONS.MAX()];
        StringBuilder regions = new StringBuilder();
        for (world.entity.WEntity e : WORLD.ENTITIES().allFast()) {
            if (e != null && e.added() && e instanceof world.entity.caravan.Shipment) {
                all++;
                Region d = ((world.entity.caravan.Shipment) e).destination();
                if (d != null && d.faction() != null) {
                    to[d.faction().index()]++;
                    if (d.faction() instanceof game.faction.player.Player) {
                        regions.append(' ').append(d.index()).append('>').append(e.faction() == null ? -1 : e.faction().index());
                    }
                }
            }
        }
        s.append(" | caravans ").append(all);
        for (int h : Hooks.humanSlots()) {
            Region c = FACTIONS.getByIndex(h).capitolRegion();
            s.append(" | to slot ").append(h).append(' ').append(to[h]).append(" (capital ").append(c == null ? -1 : c.index())
                    .append(')');
        }
        s.append(" | to humans' regions (region>faction):").append(regions);
        s.append(" | vanilla's list here ").append(new view.world.ui.panels.UICaravanList().all().size());
        return s.toString();
    }

    // ------------------------------------------------------------ carved city-states (SOS-184)

    /** Copy 1's carve before a world resync save: "inside", "border", or "X,Y". */
    public static String carve(String spec) {
        int[] at;
        if (spec.equals("inside") || spec.equals("border")) {
            at = sosdet.game.GameCarve.spot(spec.equals("border"), -1);
            if (at == null) {
                return "no spot " + spec;
            }
        } else {
            String[] xy = spec.split(",");
            at = new int[] {Integer.parseInt(xy[0]), Integer.parseInt(xy[1])};
        }
        String before = String.format(java.util.Locale.ROOT, "%016x", sosdet.game.GameCarve.layoutDigest());
        Region home = WORLD.REGIONS().map.get(at[0], at[1]);
        String homeBefore = sosdet.game.GameCarve.describe(home);
        sosdet.Carved r = sosdet.Engine.carve(at[0], at[1], "Rigstate");
        carved = r.region();
        return r + " " + sosdet.game.GameHumans.get().carves().book().find(carved) + "; layout before " + before + ", after "
                + String.format(java.util.Locale.ROOT, "%016x", sosdet.game.GameCarve.layoutDigest()) + "; "
                + sosdet.game.GameCarve.describe(WORLD.REGIONS().getByIndex(carved)) + " | home before: " + homeBefore
                + " | home after: " + sosdet.game.GameCarve.describe(home);
    }

    /** Copy 1's un-carve of its last carve before a world resync save. */
    public static String uncarve() {
        if (carved < 0) {
            return "nothing carved";
        }
        sosdet.Engine.uncarve(carved);
        String r = "uncarved region " + carved + "; layout "
                + String.format(java.util.Locale.ROOT, "%016x", sosdet.game.GameCarve.layoutDigest());
        carved = -1;
        return r;
    }

    /** wedicts: per human, the edicts on in its capital, how many are on in the rest of its realm, its Distant values above 0. */
    private static String humanEdicts() {
        StringBuilder b = new StringBuilder();
        for (int h : Hooks.humanSlots()) {
            game.faction.Faction f = FACTIONS.getByIndex(h);
            Region capital = f.capitolRegion();
            b.append("human ").append(h).append(": capital ").append(capital == null ? "none" : edictsOn(capital));
            int elsewhere = 0;
            for (int ri = 0; ri < f.realm().regions(); ri++) {
                Region reg = f.realm().region(ri);
                if (reg != capital) {
                    elsewhere += edictCount(reg);
                }
            }
            b.append(", elsewhere ").append(elsewhere).append(", distant [");
            String sep = "";
            for (world.region.pop.RDRace r : RD.RACES().all) {
                for (world.region.pop.RDEdicts.RDRaceEdict e : RD.RACES().edicts.all) {
                    double d = e.realm(r).getD(f);
                    if (d > 0) {
                        b.append(sep).append(e.info.name).append(' ').append(r.race.key)
                                .append(String.format(java.util.Locale.ROOT, " %.2f", d));
                        sep = ", ";
                    }
                }
            }
            b.append("] | ");
        }
        return b.toString();
    }

    /** wedicts npc: the NPC slots whose capitals have edicts on, with how many. */
    private static String npcEdicts() {
        StringBuilder b = new StringBuilder("npc capitals with edicts:");
        for (int i = 0; i < FACTIONS.NPCs().size(); i++) {
            FactionNPC f = FACTIONS.NPCs().get(i);
            if (f.capitolRegion() != null && edictCount(f.capitolRegion()) > 0) {
                b.append(' ').append(f.index()).append('=').append(edictCount(f.capitolRegion()));
            }
        }
        return b.toString();
    }

    private static int edictCount(Region reg) {
        int n = 0;
        for (world.region.pop.RDRace r : RD.RACES().all) {
            for (world.region.pop.RDEdicts.RDRaceEdict e : RD.RACES().edicts.all) {
                n += e.toggled(r).get(reg);
            }
        }
        return n;
    }

    private static String edictsOn(Region reg) {
        StringBuilder b = new StringBuilder("[");
        String sep = "";
        for (world.region.pop.RDRace r : RD.RACES().all) {
            for (world.region.pop.RDEdicts.RDRaceEdict e : RD.RACES().edicts.all) {
                if (e.toggled(r).get(reg) == 1) {
                    b.append(sep).append(e.info.name).append(' ').append(r.race.key);
                    sep = ", ";
                }
            }
        }
        return b.append(']').toString();
    }

    /** wslots: slot:kind:capitol region:regions for each human and each faction with land; then the other slots. */
    private static String slots() {
        StringBuilder b = new StringBuilder("slots:");
        StringBuilder free = new StringBuilder(" | no land:");
        for (int i = 0; i < FACTIONS.MAX(); i++) {
            game.faction.Faction f = FACTIONS.getByIndex(i);
            Region c = f.capitolRegion();
            boolean human = f instanceof game.faction.player.Player;
            if (!human && c == null && f.realm().regions() == 0) {
                free.append(' ').append(i);
                continue;
            }
            b.append(' ').append(i).append(':').append(human ? 'H' : 'N').append(':')
                    .append(c == null ? -1 : c.index()).append(':').append(f.realm().regions());
        }
        return b.append(free).append(" | other faction ").append(FACTIONS.otherFaction().index()).toString();
    }

    private static String carveSpots(int n) {
        StringBuilder b = new StringBuilder();
        for (boolean border : new boolean[] {false, true}) {
            b.append(border ? "border:" : "inside:");
            int after = -1;
            for (int i = 0; i < n; i++) {
                int[] at = sosdet.game.GameCarve.spot(border, after);
                if (at == null) {
                    break;
                }
                after = at[2];
                b.append(' ').append(at[0]).append(',').append(at[1]).append(" (region ")
                        .append(WORLD.REGIONS().map.get(at[0], at[1]).index()).append(')');
            }
            b.append(" | ");
        }
        return b.toString();
    }

    /**
     * The first spot, row by row, for each case of the split rule: land nobody owns, a small NPC realm (under 4 regions),
     * a big realm's region that isn't its capital, a big realm's capital, a human's region that isn't their capital.
     */
    private static String carveCases() {
        String[] names = {"nobody", "small", "breakaway", "bigcapital", "human"};
        String[] found = new String[names.length];
        int left = names.length;
        for (int tile = 0; tile < WORLD.TAREA() && left > 0; tile++) {
            int x = tile % WORLD.TWIDTH();
            int y = tile / WORLD.TWIDTH();
            Region here = WORLD.REGIONS().map.get(x, y);
            if (here == null || !here.active() || WORLD.ROADS().is(x, y) || WORLD.WATER().isBig.is(x, y)) {
                continue;
            }
            game.faction.Faction f = here.faction();
            int c;
            if (f == null) {
                c = 0;
            } else if (f instanceof game.faction.player.Player) {
                c = here.capitol() ? -1 : 4;
            } else if (f.realm().regions() < sosdet.game.carve.CarveRules.SPLIT_FROM) {
                c = 1;
            } else {
                c = here.capitol() ? 3 : 2;
            }
            if (c < 0 || found[c] != null || sosdet.game.GameCarve.problem(x, y) != null) {
                continue;
            }
            found[c] = x + "," + y + " (region " + here.index() + ", " + (f == null ? "nobody" : f.index() + " " + f.name
                    + ", " + f.realm().regions() + " regions") + ")";
            left--;
        }
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            s.append(names[i]).append(": ").append(found[i] == null ? "none" : found[i]).append(" | ");
        }
        return s.toString();
    }

    /** Every carved city-state in the world's carve book, and the walk to it from each region it is linked to. */
    private static String carvedReport() {
        StringBuilder b = new StringBuilder();
        for (sosdet.game.carve.CarveRecord c : sosdet.game.GameHumans.get().carves().book().all()) {
            Region reg = WORLD.REGIONS().getByIndex(c.region);
            b.append(c).append(" | ").append(sosdet.game.GameCarve.describe(reg));
            for (int i : c.linkedRegions()) {
                Region o = WORLD.REGIONS().getByIndex(i);
                snake2d.pathing.PathTile t = WORLD.PATH().path(o.cx(), o.cy(), reg.cx(), reg.cy());
                int steps = 0;
                for (snake2d.pathing.PathTile p = t; p != null; p = p.getParent()) {
                    steps++;
                }
                b.append(" | from region ").append(i).append(" (").append(o.cx()).append(',').append(o.cy()).append("): ")
                        .append(t == null ? "no path" : steps + " tiles walked");
            }
            if (c.newNpc() >= 0) {
                b.append(" | new NPC ").append(c.newNpc()).append(' ')
                        .append(game.faction.FACTIONS.getByIndex(c.newNpc()).name).append(" sanctified ")
                        .append(((game.faction.npc.FactionNPC) game.faction.FACTIONS.getByIndex(c.newNpc())).sanctified);
            }
            b.append(" || ");
        }
        return b.length() == 0 ? "no carved region" : b.toString();
    }

    /** What {@code wfrozen} notes (SOS-193). */
    public static String frozenProbe(int slot) {
        game.faction.Faction f = FACTIONS.getByIndex(slot);
        StringBuilder s = new StringBuilder("frozen probe of slot " + slot + ": frozen " + Engine.frozen(slot) + ", regions "
                + f.realm().regions() + ", capital " + (f.capitolRegion() == null ? "none" : f.capitolRegion().index())
                + ", armies");
        for (int i = 0; i < f.armies().all().size(); i++) {
            WArmy w = f.armies().all().get(i);
            s.append(' ').append(w.armyIndex()).append('@').append(w.ctx()).append(',').append(w.cty()).append(':')
                    .append(AD.men(null).get(w)).append(" men ").append(w.state().name(w));
        }
        s.append("; stances");
        for (game.faction.Faction o : FACTIONS.active()) {
            if (o != f && DIP.get(f, o) != DIP.NEUTRAL()) {
                s.append(' ').append(o.index()).append('=').append(DIP.get(f, o).key());
            }
        }
        s.append("; overlord ").append(DIP.overlord(f) == null ? -1 : DIP.overlord(f).index());
        s.append("; held ").append(sosdet.game.GameHumans.get().frozen().heldFor(slot));
        s.append("; war refused: ").append(Engine.warRefusal(slot));
        return s.toString();
    }
}
