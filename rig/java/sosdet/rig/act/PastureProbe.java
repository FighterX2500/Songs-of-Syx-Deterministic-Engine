package sosdet.rig.act;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import game.time.TIME;
import init.resources.RESOURCE;
import init.resources.RESOURCES;
import settlement.entity.ENTITY;
import settlement.entity.animal.Animal;
import settlement.entity.humanoid.Humanoid;
import settlement.main.SETT;
import settlement.misc.util.RESOURCE_TILE;
import settlement.room.food.pasture.PastureInstance;
import settlement.room.food.pasture.ROOM_PASTURE;
import snake2d.util.sprite.text.Str;
import sosdet.Engine;
import sosdet.rig.Rig;

/**
 * Rig probe (test tooling): one note per pasture with the herd and fetch state the pasture's job manager decides on
 * (animals, cubs, fetches left, tending work, the livestock search flags), what lies in its storages, the city's
 * livestock in stockpiles and what each worker is doing. Reads only; with no session it reads at once.
 */
final class PastureProbe {

    private PastureProbe() {
    }

    static void run() {
        if (Engine.active()) {
            Rig.later(PastureProbe::note);
        } else {
            note();
        }
    }

    private static void note() {
        try {
            RESOURCE live = RESOURCES.LIVESTOCK();
            StringBuilder head = new StringBuilder("pastures day ").append(TIME.days().bitsSinceStart())
                    .append(" sec ").append(String.format(java.util.Locale.ROOT, "%.0f", TIME.currentSecond()))
                    .append(" stockpiled livestock ").append(SETT.ROOMS().STOCKPILE.tally().amountTotal(live))
                    .append(" reservable ").append(SETT.ROOMS().STOCKPILE.tally().amountReservable.get(live));
            init.trade.TRADABLE tl = init.trade.TR.get(live);
            for (game.faction.FResources.RTYPE t : game.faction.FResources.RTYPE.all) {
                int[] v = {game.faction.FACTIONS.player().res().in(t).history(tl).get(0),
                    game.faction.FACTIONS.player().res().in(t).history(tl).get(1),
                    game.faction.FACTIONS.player().res().out(t).history(tl).get(0),
                    game.faction.FACTIONS.player().res().out(t).history(tl).get(1)};
                if (v[0] != 0 || v[1] != 0 || v[2] != 0 || v[3] != 0) {
                    head.append(" | ").append(t.name()).append(" in today/yday ").append(v[0]).append('/').append(v[1])
                            .append(" out ").append(v[2]).append('/').append(v[3]);
                }
            }
            for (settlement.room.spirit.temple.ROOM_TEMPLE t : SETT.ROOMS().TEMPLES.ALL) {
                if (t.resource == live && t.instancesSize() > 0) {
                    head.append(" | livestock temple ").append(t.key).append(" x").append(t.instancesSize());
                }
            }
            Str occ = new Str(128);
            for (ENTITY e : SETT.ENTITIES().getAllEnts()) {
                if (e instanceof Humanoid && ((Humanoid) e).ai().resourceCarried() == live) {
                    Humanoid h = (Humanoid) e;
                    occ.clear();
                    h.ai().getOccupation(h, occ);
                    settlement.room.main.RoomInstance w = settlement.stats.STATS.WORK().EMPLOYED.get(h);
                    head.append(" | carrying livestock ").append(h.id()).append(" at ").append(h.tc().x()).append(',')
                            .append(h.tc().y()).append(": ").append(occ).append(" works at ")
                            .append(w == null ? "-" : w.blueprint().key);
                }
            }
            Rig.note(head.toString());
            for (ROOM_PASTURE b : SETT.ROOMS().PASTURES) {
                for (int i = 0; i < b.instancesSize(); i++) {
                    Rig.note(one(b.getInstance(i), live));
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET rig: pasture probe", e);
        }
    }

    private static String one(PastureInstance p, RESOURCE live) throws ReflectiveOperationException {
        StringBuilder s = new StringBuilder("pasture ").append(p.blueprintI().key).append(" '").append(p.name())
                .append("' at ").append(p.mX()).append(',').append(p.mY());
        for (String f : new String[] {"animalsCurrent", "animalsMax", "animalsCubs", "animalsToFetch", "work", "workMax",
            "missingLivestock", "searchForLivestock", "animalsToDie"}) {
            s.append(' ').append(f).append('=').append(field(f).get(p));
        }
        int current = ((Short) field("animalsCurrent").get(p)).intValue();
        s.append(" neededWork(cur)=").append(method("neededWork", int.class).invoke(p, current));
        s.append(" needsWork=").append(method("needsWork").invoke(p));
        int domesticated = 0, cubs = 0;
        for (ENTITY e : SETT.ENTITIES().fillTiles(p.body())) {
            if (e instanceof Animal && p.is(e.physics.tileC()) && ((Animal) e).domesticated()) {
                domesticated++;
                if (((Animal) e).cub()) {
                    cubs++;
                }
            }
        }
        s.append(" herdEntities=").append(domesticated).append(" herdCubs=").append(cubs);
        StringBuilder st = new StringBuilder();
        int reservedJobs = 0, fetchJobs = 0;
        for (int ty = p.body().y1(); ty < p.body().y2(); ty++) {
            for (int tx = p.body().x1(); tx < p.body().x2(); tx++) {
                if (!p.is(tx, ty)) {
                    continue;
                }
                RESOURCE_TILE t = p.resourceTile(tx, ty);
                if (t != null && t.resource() != null) {
                    st.append(' ').append(t.resource().key).append('@').append(tx).append(',').append(ty).append('=')
                            .append(t.amount()).append("/res").append(t.amount() - t.reservable());
                    continue; // a storage tile's room data is its amount, not job bits
                }
                int d = SETT.ROOMS().data.get(tx, ty);
                if ((d & 0b010) != 0) {
                    reservedJobs++;
                }
                if ((d & 0b0100) != 0) {
                    fetchJobs++;
                }
            }
        }
        s.append(" storages:").append(st).append(" reservedJobTiles=").append(reservedJobs).append(" livestockJobTiles=")
                .append(fetchJobs);
        s.append(" employed=").append(p.employees().employed());
        Str occ = new Str(128);
        for (Humanoid h : p.employees().employees()) {
            occ.clear();
            h.ai().getOccupation(h, occ);
            s.append(" | ").append(h.id()).append(": ").append(occ).append(" carry=")
                    .append(h.ai().resourceCarried() == null ? "-" : h.ai().resourceCarried().key);
        }
        return s.toString();
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = PastureInstance.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Method method(String name, Class<?>... types) throws NoSuchMethodException {
        Method m = PastureInstance.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }
}
