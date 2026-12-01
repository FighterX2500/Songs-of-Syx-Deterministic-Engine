package sosdet.rig.act;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import game.GAME;
import init.type.HGROUP;
import init.type.WGROUP;
import settlement.main.SETT;
import settlement.maintenance.MAINTENANCE;
import settlement.room.home.house.HomeInstance;
import settlement.room.main.Room;
import settlement.room.main.RoomBlueprint;
import settlement.room.main.RoomBlueprintImp;
import settlement.room.main.RoomBlueprintIns;
import settlement.room.main.RoomInstance;
import settlement.room.main.furnisher.FurnisherItem;
import settlement.room.main.placement.RoomPlacer;
import settlement.room.main.throne.THRONE;
import snake2d.util.datatypes.AREA;
import snake2d.util.datatypes.COORDINATE;
import snake2d.util.datatypes.Coo;
import snake2d.util.datatypes.DIR;
import snake2d.util.datatypes.RECTANGLE;
import snake2d.util.datatypes.Rec;
import snake2d.util.sets.Bitmap2D;
import sosdet.game.cmd.Refurnish;
import sosdet.game.cmd.Rooms;
import sosdet.game.cmd.Tools;
import sosdet.rig.Rig;
import view.main.VIEW;
import view.sett.ui.bottom.RoomUpgrader;
import view.sett.ui.room.construction.UIRoomPlacer;
import view.tool.PLACER_TYPE;
import view.tool.PlacableFixed;
import view.tool.PlacableMulti;

/**
 * The rig's scripted player: tool actions, each the call the game's UI makes (SOS-34). Targets resolve the same way in
 * every run of a save: the n-th instance of a blueprint, the n-th house met row by row, the first free spot ring by
 * ring around the throne.
 */
public final class ToolActions {

    private ToolActions() {
    }

    /** Queues the action named by {@code a[0]} to run outside the step; false if this area has no such action. */
    public static boolean run(String[] a) {
        switch (a[0]) {
        case "planmode": // planmode 1|0: the bottom bar's planning-mode button
            boolean on = a[1].equals("1");
            Rig.later(() -> {
                if (!Tools.planMode(on)) {
                    SETT.JOBS().planMode.set(on);
                }
            });
            return true;
        case "toolarea": // toolarea <tool> <blueprint key> <n>: a square drag of an area tool over that room
            String tool = a[1];
            String key = a[2];
            int n = Integer.parseInt(a[3]);
            Rig.later(() -> multi(tool(tool), room(key, n).body()));
            return true;
        case "homeassign": // homeassign <n> all|none: the homes tool dragged over the n-th house
            int home = Integer.parseInt(a[1]);
            boolean all = a[2].equals("all");
            Rig.later(() -> {
                Box area = new Box(house(home).body());
                HGROUP.HTypeBitsImp bits = new HGROUP.HTypeBitsImp(all);
                for (int y = area.body.y1(); y < area.body.y2(); y++) {
                    for (int x = area.body.x1(); x < area.body.x2(); x++) {
                        if (SETT.ROOMS().HOME.getter.get(x, y) != null && !Tools.homeAssign(bits, x, y, area)) {
                            throw new IllegalStateException("SOSDET rig: homeassign was not captured");
                        }
                    }
                }
            });
            return true;
        case "workgroups": // workgroups <blueprint key> <n> all|none: the work groups tool dragged over that room
            String wkey = a[1];
            int wn = Integer.parseInt(a[2]);
            boolean wall = a[3].equals("all");
            Rig.later(() -> {
                RoomInstance room = room(wkey, wn);
                Box area = new Box(room.body());
                WGROUP.HTypeBitsImp bits = new WGROUP.HTypeBitsImp(wall);
                for (int y = area.body.y1(); y < area.body.y2(); y++) {
                    for (int x = area.body.x1(); x < area.body.x2(); x++) {
                        if (SETT.ROOMS().map.get(x, y) == room && !Tools.workGroups(bits, x, y, area)) {
                            throw new IllegalStateException("SOSDET rig: workgroups was not captured");
                        }
                    }
                }
            });
            return true;
        case "homeodd": // homeodd <n>: the odd-jobber mover on the n-th house's service tile, cursor 0
            int odd = Integer.parseInt(a[1]);
            Rig.later(() -> {
                HomeInstance h = house(odd);
                if (!Tools.homeOdd(h.serviceX(), h.serviceY(), 0)) {
                    throw new IllegalStateException("SOSDET rig: homeodd was not captured");
                }
            });
            return true;
        case "roomitem": // roomitem <blueprint key> <group>: a one-item room at the first free spot around the throne
            String ikey = a[1];
            int group = Integer.parseInt(a[2]);
            Rig.later(() -> {
                RoomPlacer placer = SETT.ROOMS().placement.placer;
                placer.init((RoomBlueprintImp) blueprint(ikey), 0);
                click(placer.item(group));
                placer.init(null, 0); // the construction tool closing
            });
            return true;
        case "throne": // throne: the throne mover at the first free spot around the throne
            Rig.later(() -> click((PlacableFixed) SETT.ROOMS().THRONE.placer));
            return true;
        case "plan": // plan <blueprint key> <w> <h> [upgrade]: the room tool dragged over the first free w x h rectangle
            String pkey = a[1];
            int pw = Integer.parseInt(a[2]);
            int ph = Integer.parseInt(a[3]);
            int up = a.length > 4 ? Integer.parseInt(a[4]) : 0;
            Rig.later(() -> plan(pkey, pw, ph, up, null, false, false));
            return true;
        case "plan-cave": // plan-cave <blueprint key> <w> <h>: as plan, on the first free rectangle with a cave tile
            // next to it, so its walls there are cave fills, whose check reads the jobs around them (SOS-181)
            String ckey = a[1];
            int cw = Integer.parseInt(a[2]);
            int ch = Integer.parseInt(a[3]);
            Rig.later(() -> plan(ckey, cw, ch, 0, null, false, true));
            return true;
        case "plan-items": // plan-items <n> [group]: n items of the plan's furniture group (default 0), each at the
            // first spot it fits
            int items = Integer.parseInt(a[1]);
            int igroup = a.length > 2 ? Integer.parseInt(a[2]) : 0;
            Rig.later(() -> planItems(items, igroup));
            return true;
        case "plan-item-cave": // plan-item-cave <group>: one item of the group with a work tile beside a cave tile
            // (SOS-181: a cave doorway there makes the cave fill's check read the jobs around that work tile)
            int cgroup = Integer.parseInt(a[1]);
            Rig.later(() -> planItemCave(cgroup));
            return true;
        case "plan-door": // plan-door [cave]: the doorway tool on the first wall tile next to the plan where a doorway
            // fits; with cave, only on a cave tile (SOS-181: its wall check is the cave fill's, which reads the jobs)
            boolean dcave = a.length > 1 && a[1].equals("cave");
            Rig.later(() -> planDoor(dcave));
            return true;
        case "build": // build: the plan's Build button (SFrame), then the tool closing (Config.deactivateAction)
            Rig.later(ToolActions::build);
            return true;
        case "build-plan": // build-plan <key> <w> <h> over|apart: Build, and in the same frame a new plan, laid over
            // the built plan's corner or apart from it, so the built plan's command lands while the new plan is local
            String bkey = a[1];
            int bw = Integer.parseInt(a[2]);
            int bh = Integer.parseInt(a[3]);
            boolean over = a[4].equals("over");
            Rig.later(() -> {
                Rec built = new Rec(instance().body());
                build();
                plan(bkey, bw, bh, 0, built, over, false);
            });
            return true;
        case "game-save": // game-save: the game's own quick save (the menu's), here while a plan is open; the plan stays
            // out of the save (ADR 0003) and the copies stay identical
            Rig.later(ToolActions::gameSave);
            return true;
        case "plan-cancel": // plan-cancel: the room tool closing without a build
            Rig.later(ToolActions::cancel);
            return true;
        case "look-site": // look-site: the city's camera on the construction site nearest the throne, so its jobs draw
            Rig.later(() -> {
                COORDINATE c = site();
                VIEW.s().activate();
                VIEW.s().getWindow().centererTile.set(c.x(), c.y());
                Rig.note("look-site: the camera at " + c.x() + "," + c.y());
            });
            return true;
        case "refurnish": // refurnish <key prefix> [n] | refurnish site: the room panel's refurnish button on the n-th
            // area room whose blueprint key starts with the prefix, or a click on the construction site nearest the
            // throne
            String rkey = a[1];
            int rn = a.length > 2 ? Integer.parseInt(a[2]) : 0;
            Rig.later(() -> refurnish(rkey, rn));
            return true;
        case "refurnish-removed": // refurnish-removed <key prefix> [n]: a refurnish, and in the same frame that room's
            // delete as another PC's player sends it (the hook's own call: on this PC the plan holds the room's tiles)
            String mkey = a[1];
            int mn = a.length > 2 ? Integer.parseInt(a[2]) : 0;
            Rig.later(() -> {
                RoomInstance room = areaRoom(mkey, mn);
                refurnish(mkey, mn);
                if (!Rooms.remove(room, room.mX(), room.mY(), true, false)) {
                    throw new IllegalStateException("SOSDET rig: refurnish-removed: the delete was not captured");
                }
            });
            return true;
        case "plan-drop-item": // plan-drop-item <n> [group]: the item tool's undo on the plan's first n items (of that
            // furniture group), row by row
            int drop = Integer.parseInt(a[1]);
            int dgroup = a.length > 2 ? Integer.parseInt(a[2]) : -1;
            Rig.later(() -> dropItems(drop, dgroup));
            return true;
        case "plan-grow": // plan-grow <n>: the area tool dragged over n rows below the plan, or above it, or n columns
            // right or left of it
            int rows = Integer.parseInt(a[1]);
            Rig.later(() -> grow(rows));
            return true;
        case "plan-shrink": // plan-shrink <n>: the area tool's undo dragged over the plan's last n rows
            int shrink = Integer.parseInt(a[1]);
            Rig.later(() -> {
                RECTANGLE b = new Rec(instance().body());
                drag((PlacableMulti) SETT.ROOMS().placement.placer.area().getUndo(),
                        new Box(new Rec(b.x1(), b.x2(), b.y2() - shrink, b.y2())));
            });
            return true;
        case "plan-trash": // plan-trash: the room tool's trash button (SFrame): no build, then the tool closing
            Rig.later(ToolActions::trash);
            return true;
        case "plan-maint": // plan-maint <key prefix> [n]: the minimap's maintenance overlay on during a refurnish plan
            // of that room, and the reads its drawing makes on every tile; the room's saved maintenance bits must stay
            // (SOS-181)
            String mtkey = a[1];
            int mtn = a.length > 2 ? Integer.parseInt(a[2]) : 0;
            Rig.later(() -> planMaint(areaRoom(mtkey, mtn)));
            return true;
        case "plan-switch-tool": // plan-switch-tool: the delete tool picked while a refurnish plan is open; the plan
            // must end, so that the default tool's hover, delete and Ctrl-click find the room itself (SOS-181)
            Rig.later(ToolActions::planSwitchTool);
            return true;
        default:
            return false;
        }
    }

    // ------------------------------------------------------------------ area-room planning (ADR 0003)

    /**
     * Starts planning room type {@code key} and drags its area tool over a w x h rectangle: the first one, ring by ring
     * around the throne, whose every tile the tool accepts. With {@code built}: at its corner ({@code over}), or never
     * within two tiles of it.
     */
    private static void plan(String key, int w, int h, int upgrade, RECTANGLE built, boolean over, boolean cave) {
        RoomBlueprint b = blueprint(key);
        if (!(b instanceof RoomBlueprintImp) || ((RoomBlueprintImp) b).constructor() == null
                || !((RoomBlueprintImp) b).constructor().usesArea()) {
            throw new IllegalArgumentException("SOSDET rig: " + key + " is no area room");
        }
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        placer.init((RoomBlueprintImp) b, 0);
        placer.setUpgrade(upgrade);
        PlacableMulti tool = (PlacableMulti) placer.area();
        if (built != null && over && fitsArea(tool, built.x1(), built.y1(), w, h)) {
            drag(tool, new Box(new Rec(built.x1(), built.x1() + w, built.y1(), built.y1() + h)));
            return;
        }
        COORDINATE c = THRONE.coo();
        int reach = cave ? Math.max(SETT.TWIDTH, SETT.THEIGHT) : 150; // caves are rare: the whole map
        for (int d = 1; d < reach; d++) {
            for (int y = c.y() - d; y <= c.y() + d; y++) {
                for (int x = c.x() - d; x <= c.x() + d; x++) {
                    boolean ring = y == c.y() - d || y == c.y() + d || x == c.x() - d || x == c.x() + d;
                    if (!ring || built != null && !over && near(built, x, y, w, h) || cave && !caveNext(x, y, w, h)
                            || !fitsArea(tool, x, y, w, h)) {
                        continue;
                    }
                    if (cave) {
                        Rig.note("plan-cave: " + key + " at " + x + "," + y);
                    }
                    drag(tool, new Box(new Rec(x, x + w, y, y + h)));
                    return;
                }
            }
        }
        throw new IllegalStateException("SOSDET rig: no free " + w + "x" + h + (cave ? " area by a cave" : " area")
                + " for " + key);
    }

    /** Whether a tile of the ring around the w x h rectangle at x,y is a cave. */
    private static boolean caveNext(int x, int y, int w, int h) {
        if (!SETT.IN_BOUNDS(x - 1, y - 1) || !SETT.IN_BOUNDS(x + w, y + h)) {
            return false;
        }
        for (int ty = y - 1; ty <= y + h; ty++) {
            for (int tx = x - 1; tx <= x + w; tx++) {
                boolean ring = ty == y - 1 || ty == y + h || tx == x - 1 || tx == x + w;
                if (ring && SETT.IN_BOUNDS(tx, ty) && SETT.TERRAIN().CAVE.is(tx, ty)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean near(RECTANGLE r, int x, int y, int w, int h) {
        return x < r.x2() + 2 && x + w > r.x1() - 2 && y < r.y2() + 2 && y + h > r.y1() - 2;
    }

    private static boolean fitsArea(PlacableMulti tool, int x1, int y1, int w, int h) {
        Box box = new Box(new Rec(x1, x1 + w, y1, y1 + h));
        for (int y = y1; y < y1 + h; y++) {
            for (int x = x1; x < x1 + w; x++) {
                if (tool.isPlacable(x, y, box, PLACER_TYPE.SQUARE) != null) {
                    return false;
                }
            }
        }
        return true;
    }

    /** PlacableMultiTool.place, V71.44: the room's area tool after a square drag (its plan stays on this PC). */
    private static void drag(PlacableMulti tool, Box box) {
        tool.finishChecking(box);
        if (tool.isPlacable(box, PLACER_TYPE.SQUARE) != null) {
            throw new IllegalStateException("SOSDET rig: the area tool refused " + box.body);
        }
        for (int y = box.body.y1(); y < box.body.y2(); y++) {
            for (int x = box.body.x1(); x < box.body.x2(); x++) {
                if (tool.isPlacable(x, y, box, PLACER_TYPE.SQUARE) == null) {
                    tool.place(x, y, box, PLACER_TYPE.SQUARE);
                }
            }
        }
        tool.finishPlacing(box);
    }

    /** PlacableFixedTool.click with the plan's furniture group, n times, each at the first spot row by row. */
    private static void planItems(int n, int group) {
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        if (placer.blueprint() == null) {
            throw new IllegalStateException("SOSDET rig: plan-items without a plan");
        }
        PlacableFixed p = placer.item(group);
        RECTANGLE b = new Rec(instance().body());
        for (int k = 0; k < n; k++) {
            if (!placeFirst(p, b)) {
                throw new IllegalStateException("SOSDET rig: no spot for item " + k + " of " + p.name());
            }
        }
    }

    /**
     * One item of the group, at the first spot and rotation where one of its work tiles ({@code mustBeReachable}) lies
     * beside a cave tile outside the plan; any other placement tried is undone with the item tool's undo (SOS-181).
     */
    private static void planItemCave(int group) {
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        if (placer.blueprint() == null) {
            throw new IllegalStateException("SOSDET rig: plan-item-cave without a plan");
        }
        Room.RoomInstanceImp ins = instance();
        RECTANGLE b = new Rec(ins.body());
        PlacableFixed p = placer.item(group);
        for (int rot = 0; rot < 4; rot++) {
            p.rotSet(rot);
            for (int y = b.y1(); y < b.y2(); y++) {
                for (int x = b.x1(); x < b.x2(); x++) {
                    if (!fits(p, x, y)) {
                        continue;
                    }
                    int w = p.width();
                    int h = p.height();
                    for (int dy = 0; dy < h; dy++) {
                        for (int dx = 0; dx < w; dx++) {
                            p.place(x + dx, y + dy, dx, dy);
                        }
                    }
                    p.afterPlaced(x, y);
                    if (workTileByCave(ins, x, y, w, h)) {
                        Rig.note("plan-item-cave: " + p.name() + " at " + x + "," + y + ", rotation " + rot);
                        return;
                    }
                    ((PlacableMulti) p.getUndo()).place(x, y, null, null);
                }
            }
        }
        throw new IllegalStateException("SOSDET rig: no spot for " + p.name() + " with a work tile by a cave");
    }

    private static boolean workTileByCave(Room.RoomInstanceImp ins, int x1, int y1, int w, int h) {
        for (int y = y1; y < y1 + h; y++) {
            for (int x = x1; x < x1 + w; x++) {
                if (SETT.ROOMS().fData.tile.get(x, y) == null || !SETT.ROOMS().fData.tile.get(x, y).mustBeReachable) {
                    continue;
                }
                for (int i = 0; i < DIR.ORTHO.size(); i++) {
                    int nx = x + DIR.ORTHO.get(i).x();
                    int ny = y + DIR.ORTHO.get(i).y();
                    if (SETT.IN_BOUNDS(nx, ny) && !ins.is(nx, ny) && SETT.TERRAIN().CAVE.is(nx, ny)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean placeFirst(PlacableFixed p, RECTANGLE b) {
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                if (fits(p, x, y)) {
                    for (int dy = 0; dy < p.height(); dy++) {
                        for (int dx = 0; dx < p.width(); dx++) {
                            p.place(x + dx, y + dy, dx, dy);
                        }
                    }
                    p.afterPlaced(x, y);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The doorway tool on the first tile, row by row from the bottom (away from the furniture plan-items puts in the
     * top rows), beside a side of the plan (not only its corner) where it fits.
     */
    private static void planDoor(boolean cave) {
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        Room.RoomInstanceImp ins = instance();
        RECTANGLE b = new Rec(ins.body());
        for (int y = b.y2(); y >= b.y1() - 1; y--) {
            for (int x = b.x1() - 1; x <= b.x2(); x++) {
                Box tile = new Box(new Rec(x, x + 1, y, y + 1));
                if (ins.is(x, y) || !besideSide(ins, x, y)
                        || cave && (!SETT.TERRAIN().CAVE.is(x, y) || !besideWorkTile(ins, x, y))
                        || placer.placerDoor.isPlacable(x, y, tile, PLACER_TYPE.SQUARE) != null) {
                    continue;
                }
                placer.placerDoor.place(x, y, tile, PLACER_TYPE.SQUARE);
                if (cave) {
                    Rig.note("plan-door: a doorway on the cave at " + x + "," + y);
                }
                return;
            }
        }
        throw new IllegalStateException("SOSDET rig: no spot for a doorway" + (cave ? " on a cave" : ""));
    }

    /** Whether a plan tile beside x,y holds an item's work tile ({@code mustBeReachable}), as the cave fill's check
     * ({@code SettPlacability.willBlock}) looks for. */
    private static boolean besideWorkTile(Room.RoomInstanceImp ins, int x, int y) {
        for (int i = 0; i < DIR.ORTHO.size(); i++) {
            int nx = x + DIR.ORTHO.get(i).x();
            int ny = y + DIR.ORTHO.get(i).y();
            if (ins.is(nx, ny) && SETT.ROOMS().fData.tile.get(nx, ny) != null
                    && SETT.ROOMS().fData.tile.get(nx, ny).mustBeReachable) {
                return true;
            }
        }
        return false;
    }

    private static boolean besideSide(Room.RoomInstanceImp ins, int x, int y) {
        for (int i = 0; i < DIR.ORTHO.size(); i++) {
            if (ins.is(x + DIR.ORTHO.get(i).x(), y + DIR.ORTHO.get(i).y())) {
                return true;
            }
        }
        return false;
    }

    /** SFrame's Build (create, V71.44), then the tool closing; in a session the create hook makes it one command. */
    private static void build() {
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        CharSequence problem = placer.createProblem();
        if (problem != null) {
            throw new IllegalStateException("SOSDET rig: build: " + problem);
        }
        if (Refurnish.planning()) { // SFrame's create action exactly: the hook ends the refurnish plan
            placer.create();
            boolean captured = !Refurnish.planning();
            VIEW.s().tools.placer.deactivate();
            if (!captured) {
                throw new IllegalStateException("SOSDET rig: the refurnish build was not captured");
            }
            return;
        }
        placer.create();
        boolean captured = instance().area() > 0; // a vanilla create leaves the placer empty
        placer.init(null, 0);
        if (!captured) {
            throw new IllegalStateException("SOSDET rig: build was not captured");
        }
    }

    /** The room tool closing without a build: the tool itself for a refurnish (Config.deactivateAction). */
    private static void cancel() {
        if (!Refurnish.planning()) {
            SETT.ROOMS().placement.placer.init(null, 0);
            return;
        }
        VIEW.s().tools.placer.deactivate();
        if (Refurnish.planning()) {
            throw new IllegalStateException("SOSDET rig: the refurnish plan outlived its tool");
        }
    }

    /** UIRoom's refurnish button ({@code reconstruct(room)}), or UIRooms' click on a construction site. */
    private static void refurnish(String key, int n) {
        UIRoomPlacer ui = VIEW.s().ui.placer;
        Room room;
        if (key.equals("site")) {
            COORDINATE c = site();
            room = SETT.ROOMS().map.get(c.x(), c.y());
            ui.reconstruct(c.x(), c.y());
        } else {
            room = areaRoom(key, n);
            ui.reconstruct((RoomInstance) room);
        }
        if (!Refurnish.planning()) {
            throw new IllegalStateException("SOSDET rig: refurnish " + key + " made no plan");
        }
        CharSequence problem = SETT.ROOMS().placement.placer.createProblem();
        Rig.note("refurnish " + key + ": " + room.constructor().blue().key + " at " + room.mX(0, 0) + "," + room.mY(0, 0)
                + ", plan made, " + (problem == null ? "no problem" : "problem: " + problem));
    }

    /** The n-th instance, blueprint by blueprint, of an area room whose key starts with {@code prefix}. */
    static RoomInstance areaRoom(String prefix, int n) {
        int seen = 0;
        for (RoomBlueprint b : SETT.ROOMS().all()) {
            if (!b.key.startsWith(prefix) || !(b instanceof RoomBlueprintIns<?>)) {
                continue;
            }
            RoomBlueprintIns<?> ins = (RoomBlueprintIns<?>) b;
            if (ins.constructor() == null || !ins.constructor().usesArea()) {
                continue;
            }
            for (int i = 0; i < ins.instancesSize(); i++) {
                if (seen++ == n) {
                    return ins.getInstance(i);
                }
            }
        }
        throw new IllegalArgumentException("SOSDET rig: no area room " + prefix + " " + n);
    }

    /** A tile of the area room's construction site nearest the throne, ring by ring, on the whole map (plan-cave). */
    private static COORDINATE site() {
        COORDINATE c = THRONE.coo();
        for (int d = 1; d < Math.max(SETT.TWIDTH, SETT.THEIGHT); d++) {
            for (int y = c.y() - d; y <= c.y() + d; y++) {
                for (int x = c.x() - d; x <= c.x() + d; x++) {
                    if (SETT.IN_BOUNDS(x, y) && site(SETT.ROOMS().map.get(x, y))) {
                        return new Coo(x, y);
                    }
                }
            }
        }
        throw new IllegalArgumentException("SOSDET rig: no construction site");
    }

    /**
     * A construction site that can be refurnished ({@code PLACEMENT.canReconstruct}): a room instance that is no
     * finished room ({@code ConstructionInstance} is package-private), of an area room, and not the placer's own plan
     * (left on the map by a refused Build).
     */
    private static boolean site(Room r) {
        return r instanceof Room.RoomInstanceImp && !(r instanceof RoomInstance) && r != instance()
                && r.constructor() != null && r.constructor().usesArea();
    }

    /** The item tool's undo ({@code PlacerItemArea}'s Remove Item) on the plan's first n items, row by row. */
    private static void dropItems(int n, int group) {
        RoomPlacer placer = SETT.ROOMS().placement.placer;
        Room.RoomInstanceImp ins = instance();
        RECTANGLE b = new Rec(ins.body());
        for (int k = 0; k < n; k++) {
            if (!dropFirst(placer, ins, b, group)) {
                throw new IllegalStateException("SOSDET rig: plan-drop-item: the plan has " + k + " items");
            }
        }
    }

    private static boolean dropFirst(RoomPlacer placer, Room.RoomInstanceImp ins, RECTANGLE b, int group) {
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                FurnisherItem it = ins.is(x, y) ? SETT.ROOMS().fData.item.get(x, y) : null;
                if (it != null && (group < 0 || it.group.index() == group)) {
                    ((PlacableMulti) placer.item(it.group.index()).getUndo()).place(x, y, null, null);
                    return true;
                }
            }
        }
        return false;
    }

    /** The area tool dragged over n rows below the plan or above it, or n columns right or left of it: the first free. */
    private static void grow(int rows) {
        PlacableMulti tool = (PlacableMulti) SETT.ROOMS().placement.placer.area();
        RECTANGLE b = new Rec(instance().body());
        if (fitsArea(tool, b.x1(), b.y2(), b.width(), rows)) {
            drag(tool, new Box(new Rec(b.x1(), b.x2(), b.y2(), b.y2() + rows)));
            return;
        }
        if (fitsArea(tool, b.x1(), b.y1() - rows, b.width(), rows)) {
            drag(tool, new Box(new Rec(b.x1(), b.x2(), b.y1() - rows, b.y1())));
            return;
        }
        if (fitsArea(tool, b.x2(), b.y1(), rows, b.height())) {
            drag(tool, new Box(new Rec(b.x2(), b.x2() + rows, b.y1(), b.y2())));
            return;
        }
        if (fitsArea(tool, b.x1() - rows, b.y1(), rows, b.height())) {
            drag(tool, new Box(new Rec(b.x1() - rows, b.x1(), b.y1(), b.y2())));
            return;
        }
        throw new IllegalStateException("SOSDET rig: plan-grow: no free rows beside " + b);
    }

    /** SFrame's trash button: {@code state.config.build = false} (package-private), then the tool closing. */
    private static void trash() {
        try {
            Field state = UIRoomPlacer.class.getDeclaredField("state");
            state.setAccessible(true);
            Object s = state.get(VIEW.s().ui.placer);
            Field config = s.getClass().getDeclaredField("config");
            config.setAccessible(true);
            Object c = config.get(s);
            Field build = c.getClass().getDeclaredField("build");
            build.setAccessible(true);
            build.setBoolean(c, false);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: no trash flag in the room tool (V71.44 expected)", e);
        }
        VIEW.s().tools.placer.deactivate();
    }

    /**
     * The maintenance overlay over a refurnish plan: its drawing reads {@code MAINTENANCE.isser} and {@code resource} on
     * each tile, and a read clears the saved bit where no room validates it, as the plan's room doesn't. The bits are
     * counted from the private bitmap before and after, so the count itself clears nothing.
     */
    private static void planMaint(RoomInstance room) {
        if (!Refurnish.planning()) {
            throw new IllegalStateException("SOSDET rig: plan-maint: no refurnish plan open");
        }
        RECTANGLE b = new Rec(room.body());
        int before = maintBits(b);
        VIEW.s().overlayThing.set(SETT.OVERLAY().MAINTENANCE);
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                SETT.MAINTENANCE().isser.is(x, y);
                SETT.MAINTENANCE().resource.get(x, y);
            }
        }
        int after = maintBits(b);
        Rig.note("plan-maint: " + room.blueprint().key + " maintenance bits " + before + " before the overlay's reads, "
                + after + " after");
        if (after != before) {
            throw new IllegalStateException("SOSDET rig: plan-maint: the overlay cleared " + (before - after)
                    + " maintenance bits outside the step");
        }
    }

    private static int maintBits(RECTANGLE b) {
        Bitmap2D bits;
        try {
            Field f = MAINTENANCE.class.getDeclaredField("pisser");
            f.setAccessible(true);
            bits = (Bitmap2D) f.get(SETT.MAINTENANCE());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: no MAINTENANCE.pisser (V71.44 expected)", e);
        }
        int n = 0;
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                if (bits.is(x, y)) {
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * Another tool picked while a refurnish plan is open: the plan must end with the room tool, and no tile may keep the
     * plan's room, since the default tool's hover, the delete tool and Ctrl-click fail on it (SOS-181 audit).
     */
    private static void planSwitchTool() {
        if (!Refurnish.planning()) {
            throw new IllegalStateException("SOSDET rig: plan-switch-tool: no refurnish plan open");
        }
        Room.RoomInstanceImp plan = instance();
        RECTANGLE b = new Rec(plan.body());
        VIEW.s().tools.place(SETT.ROOMS().DELETE);
        if (Refurnish.planning()) {
            throw new IllegalStateException("SOSDET rig: the refurnish plan outlived its tool");
        }
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                if (SETT.ROOMS().map.get(x, y) == plan) {
                    throw new IllegalStateException("SOSDET rig: the plan's room is left at " + x + "," + y);
                }
            }
        }
        VIEW.s().tools.placer.deactivate();
        Rig.note("plan-switch-tool: the plan ended with the room tool, no plan tile left");
    }

    /** The room placer's plan (its class is package-private in V71.44). */
    /** The menu's quick save; the save itself notes the plan tiles it finds on the map (none), then the plan's own. */
    private static void gameSave() {
        boolean[] first = {true};
        GAME.saver().onBeforeSave(path -> {
            if (first[0]) {
                first[0] = false;
                Rig.note("game-save: plan tiles in the save " + planTiles());
            }
        });
        long t0 = System.nanoTime();
        if (!GAME.saver().saveNamed("QuickSave", 3, true)) {
            throw new IllegalStateException("SOSDET rig: game-save: the game refused to save now");
        }
        long t1 = System.nanoTime();
        System.gc(); // one more, alone: what each of the save's own two calls costs (SyxSpeed plan, stage 5)
        long t2 = System.nanoTime();
        Rig.note("game-save: plan tiles after it " + planTiles() + "; save " + (t1 - t0) / 1_000_000 + " ms, a System.gc() "
                + (t2 - t1) / 1_000_000 + " ms");
    }

    private static int planTiles() {
        Room.RoomInstanceImp ins = instance();
        RECTANGLE b = new Rec(ins.body());
        int n = 0;
        for (int y = b.y1(); y < b.y2(); y++) {
            for (int x = b.x1(); x < b.x2(); x++) {
                if (ins.is(x, y)) {
                    n++;
                }
            }
        }
        return n;
    }

    private static Room.RoomInstanceImp instance() {
        return (Room.RoomInstanceImp) SETT.ROOMS().placement.embryo;
    }

    private static PlacableMulti tool(String name) {
        switch (name) {
        case "dormant":
            return SETT.JOBS().tool_dormant;
        case "activate":
            return SETT.JOBS().tool_activate;
        case "repair":
            return SETT.JOBS().tool_repair;
        case "mainton":
            return (PlacableMulti) SETT.MAINTENANCE().enablePlacer;
        case "maintoff":
            return (PlacableMulti) SETT.MAINTENANCE().enablePlacer.getUndo();
        case "upgrade":
            return new RoomUpgrader();
        default:
            throw new IllegalArgumentException("SOSDET rig: no area tool " + name);
        }
    }

    /** PlacableMultiTool.place after a square drag: its hook makes the drag one command. */
    private static void multi(PlacableMulti tool, RECTANGLE body) {
        if (!Tools.multiPlace(tool, PLACER_TYPE.SQUARE, new Box(body))) {
            throw new IllegalStateException("SOSDET rig: " + tool.name() + " was not captured");
        }
    }

    /** PlacableFixedTool.click at the first spot the placer fits, ring by ring around the throne. */
    static void click(PlacableFixed p) {
        COORDINATE c = THRONE.coo();
        for (int d = 1; d < 150; d++) {
            for (int y = c.y() - d; y <= c.y() + d; y++) {
                for (int x = c.x() - d; x <= c.x() + d; x++) {
                    boolean ring = y == c.y() - d || y == c.y() + d || x == c.x() - d || x == c.x() + d;
                    if (ring && fits(p, x, y)) {
                        for (int dy = 0; dy < p.height(); dy++) {
                            for (int dx = 0; dx < p.width(); dx++) {
                                p.place(x + dx, y + dy, dx, dy);
                            }
                        }
                        p.afterPlaced(x, y);
                        return;
                    }
                }
            }
        }
        throw new IllegalStateException("SOSDET rig: no spot for " + p.name());
    }

    private static boolean fits(PlacableFixed p, int x1, int y1) {
        if (!SETT.IN_BOUNDS(x1, y1) || !SETT.IN_BOUNDS(x1 + p.width(), y1 + p.height())
                || p.placableWhole(x1, y1) != null) {
            return false;
        }
        for (int dy = 0; dy < p.height(); dy++) {
            for (int dx = 0; dx < p.width(); dx++) {
                if (p.placable(x1 + dx, y1 + dy, dx, dy) != null) {
                    return false;
                }
            }
        }
        return true;
    }

    private static RoomBlueprint blueprint(String key) {
        RoomBlueprint b = SETT.ROOMS().collection.tryGet(key);
        if (b == null) {
            throw new IllegalArgumentException("SOSDET rig: no room blueprint " + key);
        }
        return b;
    }

    private static RoomInstance room(String key, int n) {
        RoomBlueprint b = blueprint(key);
        if (!(b instanceof RoomBlueprintIns<?>) || ((RoomBlueprintIns<?>) b).instancesSize() <= n) {
            throw new IllegalArgumentException("SOSDET rig: no room " + key + " " + n);
        }
        return ((RoomBlueprintIns<?>) b).getInstance(n);
    }

    /** The n-th house met scanning the map row by row. */
    private static HomeInstance house(int n) {
        List<HomeInstance> seen = new ArrayList<>();
        for (int y = 0; y < SETT.THEIGHT; y++) {
            for (int x = 0; x < SETT.TWIDTH; x++) {
                HomeInstance h = SETT.ROOMS().HOME.getter.get(x, y);
                if (h != null && !seen.contains(h)) {
                    if (seen.size() == n) {
                        return h;
                    }
                    seen.add(h);
                }
            }
        }
        throw new IllegalArgumentException("SOSDET rig: no house " + n);
    }

    /** A filled rectangle, as a square drag gives it. */
    private static final class Box implements AREA {

        final Rec body;

        Box(RECTANGLE r) {
            body = new Rec(r);
        }

        @Override
        public boolean is(int tile) {
            return is(tile % SETT.TWIDTH, tile / SETT.TWIDTH);
        }

        @Override
        public boolean is(int tx, int ty) {
            return body.holdsPoint(tx, ty);
        }

        @Override
        public RECTANGLE body() {
            return body;
        }

        @Override
        public int area() {
            return body.width() * body.height();
        }
    }
}
