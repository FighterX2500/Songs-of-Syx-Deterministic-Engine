package sosdet;

/**
 * A read-only phase of the step, split into shares (engine ADR 0005): share k handles items k, k + shares, k + 2 *
 * shares and so on, and writes only those items' own output slots. So any number of shares gives the same output.
 */
public interface StepShares {

    /** Runs this share's items. Called on a step worker or the simulation thread, while nothing writes the state read. */
    void run(int share, int shares);
}
