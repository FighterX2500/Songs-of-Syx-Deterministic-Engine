package sosdet;

import java.util.Locale;

import sosdet.ai.AiMode;

/** A snapshot of a session's counters and step times. Step times in ms. */
public final class Stats {

    public final long step;
    public final long simulationDraws;
    /** Draws other threads made during a step; they went to the cosmetic stream. Expected 0. */
    public final long foreignDraws;
    public final long pathJobs;
    public final long pathNanos;
    /**
     * Path rounds of more than one job (SyxSpeed stage 8): the slowest share's time and every share's time, summed;
     * their ratio to the mean share shows how evenly the jobs split.
     */
    public final long pathSlowestNanos;
    public final long pathSharesNanos;
    /** DIAGNOSTIC (stage 8). */
    public final long pathBoundNanos;
    public final double pathCostCorrelation;
    /** Time in each battle job over every timed step: orders, centres, trajectories, in-step general, status. */
    private final long[] battleJobNanos;
    public final long timedSteps;
    public final double meanMs;
    public final double p50Ms;
    public final double p95Ms;
    public final double p99Ms;
    public final double p999Ms;
    public final double maxMs;
    public final long stepsOver100Ms;
    public final long stepsOver1S;
    public final AiMode aiMode;
    /** AI log entries applied (host and peer). */
    public final long aiApplied;
    public final long aiArtillery;
    /** AI log entries known but not applied yet. */
    public final int aiPending;
    /** Players' orders applied (speed changes included). */
    public final long ordersApplied;
    /** Players' commands applied, and skipped because their target was gone (ADR 0002). */
    public final long commandsApplied;
    public final long commandsSkipped;
    /** The speed every PC agreed on now; it sets the step length. */
    public final double agreedSpeed;
    /** State hashes taken since the last load, their cost in ms, and other PCs' hashes compared and missed. */
    public final long hashes;
    public final double hashMeanMs;
    public final double hashMaxMs;
    public final long hashesCompared;
    public final long hashesMissed;
    /** City reports taken (ADR 0005 §2), their cost in ms each, and their size in bytes: the last one and the largest. */
    public final long reports;
    public final double reportMeanMs;
    public final int reportBytes;
    public final int reportMaxBytes;
    /** World-part reads of a boost or faction value the report had no slot for, read live instead. */
    public final long reportMisses;
    /** The boost values and faction values each report holds (0 before the first report). */
    public final int reportBoosts;
    public final int reportValues;
    /** Transactions applied to the city and skipped as already applied; the most one step made (ADR 0005 §3). */
    public final long txnsApplied;
    public final long txnsSkipped;
    public final int txnsMaxInStep;
    /** Inputs the city's reports carried to the world (ADR 0005 §2). */
    public final long inputsSent;
    /** Own-city mode: reports that came in from the PC whose city the world reads (SOS-38). */
    public final long reportsReceived;

    Stats(long step, long simulationDraws, long foreignDraws, long pathJobs, long pathNanos, long pathSlowestNanos,
            long pathSharesNanos, long pathBoundNanos, double pathCostCorrelation, long[] battleJobNanos, long timedSteps,
            double meanMs, double p50Ms, double p95Ms, double p99Ms, double p999Ms, double maxMs,
            long stepsOver100Ms, long stepsOver1S, AiMode aiMode, long aiApplied, long aiArtillery, int aiPending,
            long ordersApplied, long commandsApplied, long commandsSkipped, double agreedSpeed, long hashes, double hashMeanMs, double hashMaxMs, long hashesCompared, long hashesMissed,
            long reports, long reportNanos, int reportBytes, int reportMaxBytes, long reportMisses,
            int reportBoosts, int reportValues, long txnsApplied, long txnsSkipped, int txnsMaxInStep, long inputsSent,
            long reportsReceived) {
        this.step = step;
        this.simulationDraws = simulationDraws;
        this.foreignDraws = foreignDraws;
        this.pathJobs = pathJobs;
        this.pathNanos = pathNanos;
        this.pathSlowestNanos = pathSlowestNanos;
        this.pathSharesNanos = pathSharesNanos;
        this.pathBoundNanos = pathBoundNanos;
        this.pathCostCorrelation = pathCostCorrelation;
        this.battleJobNanos = battleJobNanos;
        this.timedSteps = timedSteps;
        this.meanMs = meanMs;
        this.p50Ms = p50Ms;
        this.p95Ms = p95Ms;
        this.p99Ms = p99Ms;
        this.p999Ms = p999Ms;
        this.maxMs = maxMs;
        this.stepsOver100Ms = stepsOver100Ms;
        this.stepsOver1S = stepsOver1S;
        this.aiMode = aiMode;
        this.aiApplied = aiApplied;
        this.aiArtillery = aiArtillery;
        this.aiPending = aiPending;
        this.ordersApplied = ordersApplied;
        this.commandsApplied = commandsApplied;
        this.commandsSkipped = commandsSkipped;
        this.agreedSpeed = agreedSpeed;
        this.hashes = hashes;
        this.hashMeanMs = hashMeanMs;
        this.hashMaxMs = hashMaxMs;
        this.hashesCompared = hashesCompared;
        this.hashesMissed = hashesMissed;
        this.reports = reports;
        this.reportMeanMs = reports == 0 ? 0 : reportNanos / 1e6 / reports;
        this.reportBytes = reportBytes;
        this.reportMaxBytes = reportMaxBytes;
        this.reportMisses = reportMisses;
        this.reportBoosts = reportBoosts;
        this.reportValues = reportValues;
        this.txnsApplied = txnsApplied;
        this.txnsSkipped = txnsSkipped;
        this.txnsMaxInStep = txnsMaxInStep;
        this.inputsSent = inputsSent;
        this.reportsReceived = reportsReceived;
    }

    /** Time in a battle job, in ms per timed step: 0 orders, 1 centres, 2 trajectories, 3 general, 4 status. */
    public double battleJobMsPerStep(int job) {
        return msPerStep(battleJobNanos[job]);
    }

    private double msPerStep(long nanos) {
        return timedSteps == 0 ? 0 : nanos / 1e6 / timedSteps;
    }

    private String eachMsPerStep() {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < battleJobNanos.length; i++) {
            b.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT, "%.4f", battleJobMsPerStep(i)));
        }
        return b.append(']').toString();
    }

    /** One JSON object, for logs. */
    public String toJson() {
        return String.format(Locale.ROOT,
                "{\"step\":%d,\"simulationDraws\":%d,\"foreignDraws\":%d,\"pathJobs\":%d,\"pathMsPerStep\":%.4f,\"pathSlowestMsPerStep\":%.4f,\"pathShareMeanMsPerStep\":%.4f,\"pathBoundMsPerStep\":%.4f,\"pathCostCorrelation\":%.3f,\"battleJobsMsPerStep\":%.4f,\"battleJobsMsEach\":%s,"
                        + "\"timedSteps\":%d,\"meanMs\":%.3f,\"p50Ms\":%.1f,\"p95Ms\":%.1f,\"p99Ms\":%.1f,\"p999Ms\":%.1f,"
                        + "\"maxMs\":%.1f,\"over100Ms\":%d,\"over1S\":%d,\"ai\":\"%s\",\"aiApplied\":%d,\"aiArtillery\":%d,\"aiPending\":%d,"
                        + "\"ordersApplied\":%d,\"commandsApplied\":%d,\"commandsSkipped\":%d,\"agreedSpeed\":%.2f,\"hashes\":%d,\"hashMeanMs\":%.3f,\"hashMaxMs\":%.1f,\"hashesCompared\":%d,\"hashesMissed\":%d,"
                        + "\"reports\":%d,\"reportMeanMs\":%.3f,\"reportBytes\":%d,\"reportMaxBytes\":%d,\"reportMisses\":%d,\"reportBoosts\":%d,\"reportValues\":%d,"
                        + "\"txnsApplied\":%d,\"txnsSkipped\":%d,\"txnsMaxInStep\":%d,\"inputsSent\":%d,\"reportsReceived\":%d}",
                step, simulationDraws, foreignDraws, pathJobs, timedSteps == 0 ? 0 : pathNanos / 1e6 / timedSteps,
                msPerStep(pathSlowestNanos), msPerStep(pathSharesNanos) / PathWorkers.SHARES, msPerStep(pathBoundNanos), pathCostCorrelation,
                msPerStep(java.util.Arrays.stream(battleJobNanos).sum()), eachMsPerStep(),
                timedSteps, meanMs, p50Ms, p95Ms, p99Ms, p999Ms, maxMs, stepsOver100Ms, stepsOver1S, aiMode, aiApplied, aiArtillery,
                aiPending, ordersApplied, commandsApplied, commandsSkipped, agreedSpeed, hashes, hashMeanMs, hashMaxMs, hashesCompared, hashesMissed,
                reports, reportMeanMs, reportBytes, reportMaxBytes, reportMisses, reportBoosts,
                reportValues, txnsApplied, txnsSkipped, txnsMaxInStep, inputsSent, reportsReceived);
    }
}
