package sosdet.game;

import game.faction.FACTIONS;
import game.faction.Faction;
import world.map.regions.Region;
import world.region.RD;
import world.region.pop.RDEdicts.RDRaceEdict;
import world.region.pop.RDRace;

/**
 * The race edicts (Persecution, Exile, Massacre) a human must not inherit from the NPC it was (plan 0025). Vanilla's
 * region builder sets an NPC king's edicts on his regions; vanilla clears them when the player takes a region
 * ({@code RDEdicts}' owner change), but a human made from an NPC ({@link GameHumans#add}) takes its regions with no owner
 * change. A player's capital has no region screen, so nothing could turn them off, and the capital's update keeps the
 * realm-wide "Distant" penalty at its maximum.
 */
public final class GameEdicts {

    private GameEdicts() {
    }

    /** Every edict off on every region of {@code f}'s realm, and its Distant values 0: {@code RDEdicts.Up.init}'s rule for a player. */
    static void clear(Faction f) {
        for (int ri = 0; ri < f.realm().regions(); ri++) {
            Region reg = f.realm().region(ri);
            for (RDRace r : RD.RACES().all) {
                for (RDRaceEdict e : RD.RACES().edicts.all) {
                    e.toggled(r).set(reg, 0);
                }
            }
        }
        for (RDRace r : RD.RACES().all) {
            for (RDRaceEdict e : RD.RACES().edicts.all) {
                e.realm(r).setD(f, 0);
            }
        }
    }

    /**
     * A load in a session of a save written before plan 0025 ({@link GameHumans#edictsInherited}): every edict off on
     * each human's capital, which a human made from an NPC may have inherited. A Distant value whose edict it turned off
     * goes to 0 unless another region of the realm still has that edict on (the human's own). It runs once: every PC
     * loads that save together at a session's start, and every save written after the repair is newer, so a resync, a
     * view or a battle's end never repairs again, and an edict on a capital that moved onto the human's own edict region
     * stays. Returns how many edicts it turned off.
     */
    public static int repairCapitals() {
        if (!GameHumans.get().edictsInherited()) {
            return 0;
        }
        int off = 0;
        for (int slot : GameHumans.get().slots()) {
            Faction f = FACTIONS.getByIndex(slot);
            Region capital = f.capitolRegion();
            if (capital == null) {
                continue;
            }
            for (RDRace r : RD.RACES().all) {
                for (RDRaceEdict e : RD.RACES().edicts.all) {
                    if (e.toggled(r).get(capital) == 0) {
                        continue;
                    }
                    e.toggled(r).set(capital, 0);
                    off++;
                    if (!onElsewhere(f, capital, r, e)) {
                        e.realm(r).setD(f, 0);
                    }
                }
            }
        }
        GameHumans.get().edictsRepaired();
        return off;
    }

    private static boolean onElsewhere(Faction f, Region capital, RDRace r, RDRaceEdict e) {
        for (int ri = 0; ri < f.realm().regions(); ri++) {
            Region reg = f.realm().region(ri);
            if (reg != capital && e.toggled(r).get(reg) == 1) {
                return true;
            }
        }
        return false;
    }
}
