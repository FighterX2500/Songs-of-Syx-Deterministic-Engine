package sosdet.report;

import java.util.List;

/**
 * The city report's parts, each a run of {@link Field}s in their order, for the state hash's report section: each hash
 * record carries one hash per part, so the PC that finds a report desync names the parts that differ (N9). Part 0 is the
 * report's own: its faction, steps and inputs. Unlike the world section's parts, each part's hash is its own, so
 * every part that differs is named, not only the first.
 */
public final class ReportParts {

    /** The parts' names, part 0 first. */
    public static final List<String> NAMES = List.of("steps and inputs", "treasury and entry",
            "stock and trade tallies", "trade on its way", "trade settings", "slaves", "population",
            "laws and events", "divisions", "garrison and invasions", "boosts", "values", "unlocks", "walls");
    public static final int COUNT = NAMES.size();

    /** The first field of each part from part 1 on; a part runs to the next one's first field. */
    private static final Field[] FIRST = {Field.CREDITS, Field.HELD, Field.INCOMING, Field.SELL_PRICE_CAP,
            Field.SLAVES, Field.PHYSICAL, Field.PROSECUTION, Field.DIV_RACE, Field.GARRISON, Field.BOOST, Field.VALUE,
            Field.UNLOCK, Field.CAPITAL_WALLS};
    private static final int[] PART_OF = new int[Field.values().length];

    static {
        if (FIRST.length != COUNT - 1 || FIRST[0].ordinal() != 0) {
            throw new IllegalStateException("SOSDET: " + FIRST.length + " report parts for " + NAMES);
        }
        int part = 0;
        for (Field f : Field.values()) {
            if (part < FIRST.length && FIRST[part] == f) {
                part++;
            } else if (part < FIRST.length && f.ordinal() > FIRST[part].ordinal()) {
                throw new IllegalStateException("SOSDET: report parts out of field order at " + FIRST[part]);
            }
            PART_OF[f.ordinal()] = part;
        }
        if (part != FIRST.length) {
            throw new IllegalStateException("SOSDET: report parts out of field order");
        }
    }

    private ReportParts() {
    }

    /** The part a field's values are in, from 1. */
    public static int of(Field f) {
        return PART_OF[f.ordinal()];
    }
}
