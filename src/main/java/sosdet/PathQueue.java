package sosdet;

/**
 * The path jobs a step queued (B9, SOS-37), kept by the game's path finder. The engine runs them at the step's end,
 * split into fixed shares by {@link PathShares} (each share with its own scratch), so the answers are the same on every
 * PC.
 */
public interface PathQueue {

    int queued();

    /**
     * An estimate of job {@code job}'s search (SyxSpeed stage 8): the tiles between its start and its destination, never
     * negative. Read on the simulation thread before the shares start.
     */
    int cost(int job);

    /**
     * Runs job {@code job} with share {@code share}'s scratch. Called on a path thread or the simulation thread, while
     * the settlement holds still.
     */
    void run(int job, int share);

    /** Empties the queue, once every share has run. */
    void clear();
}
