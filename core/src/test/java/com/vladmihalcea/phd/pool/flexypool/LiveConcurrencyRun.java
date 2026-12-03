package com.vladmihalcea.phd.pool.flexypool;

import com.vladmihalcea.flexypool.FlexyPoolDataSource;
import com.vladmihalcea.phd.pool.common.util.Database;
import com.vladmihalcea.phd.pool.common.util.Workloads;
import com.vladmihalcea.phd.pool.controller.GeneticPoolSizePolicy;
import com.vladmihalcea.phd.pool.controller.Policies;
import com.vladmihalcea.phd.pool.controller.ScalingPolicy;
import com.vladmihalcea.phd.pool.controller.UslAutoScalingController;
import com.vladmihalcea.phd.pool.controller.UslPlateauController;
import com.vladmihalcea.phd.pool.controller.UslResponseTimeController;
import com.vladmihalcea.phd.pool.controller.WindowSample;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.Recorder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Runs one sizing policy live while the client concurrency changes: a closed loop of client threads with no
 * think time executes a workload through a {@link FlexyPoolDataSource} wrapping HikariCP, DBCP2, or Agroal, and a
 * {@link PolicyConnectionAcquisitionStrategy} resizes the pool every window. The number of active clients
 * follows a profile of phases (for example 8 clients for 2 minutes, then 32, then 128); the inactive clients
 * park, so changing the concurrency starts no threads ({@link ClosedLoopClients}).
 *
 * <p>Every transaction is timed from the request for a connection to its return (the response time {@code R}
 * of a client), and its acquisition wait separately, into per-window and per-phase HdrHistograms. Every
 * window records the policy's view (pool size, throughput, busy connections, wait queue) next to the measured
 * response time, and the estimates of the USL policies. The phase summaries give the mean pool size, the
 * connection-seconds held, the throughput, and the response-time percentiles per phase, and what the committed
 * transactions alone do not show: the client time lost in failed requests, the percentiles over all requests, and how
 * evenly the transactions spread over the client threads.
 *
 * <p>The suffix {@value #FAIR_GATE_SUFFIX} of a policy id sends the clients of that run through a fair gate
 * ({@link ClosedLoopClients}), so one block can run a policy with and without it. The suffix belongs to the clients, not
 * to the policy: {@link #policyId} removes it.
 *
 * @author Vlad Mihalcea
 */
public final class LiveConcurrencyRun {

    /** The pools the live experiments exercise through FlexyPool. */
    public static final String[] POOLS = {"hikari", "dbcp2", "agroal"};

    /**
     * The pool's acquisition timeout. In a closed loop, a client waits about {@code (M - N) / X} for a connection,
     * which with 128 clients, a small pool, and a TPC-C transaction exceeds a second; a timeout would count as a
     * failed transaction and remove the client from the loop for that attempt, so the timeout is long (10 s, as in
     * the JMH sweep) and the wait itself is measured instead.
     */
    private static final long ACQUISITION_TIMEOUT_MILLIS = Long.getLong("usl.live.acquisitionTimeoutMillis", 10_000);

    /** The suffix of a policy id whose clients pass a fair gate, for example {@code usl-plateau@gate:fair}. */
    public static final String FAIR_GATE_SUFFIX = "@gate:fair";

    /** Whether the clients of the run {@code id} pass a fair gate. */
    public static boolean fairGate(String id) {
        return id.contains(FAIR_GATE_SUFFIX);
    }

    /** The policy of the run {@code id}, without {@link #FAIR_GATE_SUFFIX}. */
    public static String policyId(String id) {
        return id.replace(FAIR_GATE_SUFFIX, "");
    }

    /** One phase of the concurrency profile. */
    public record Phase(int clients, long millis) {
    }

    /** Parses a profile such as {@code 8:120,32:120,128:120} (clients:seconds). */
    public static List<Phase> parseProfile(String spec) {
        List<Phase> phases = new ArrayList<>();
        for (String part : spec.split(",")) {
            String[] fields = part.trim().split(":");
            phases.add(new Phase(Integer.parseInt(fields[0].trim()), Long.parseLong(fields[1].trim()) * 1_000L));
        }
        return phases;
    }

    /** One decision window. Times are in milliseconds, sizes in connections. */
    public record WindowRow(double timeSeconds, int phase, int clients, int poolSize, int targetSize,
                            int openConnections, double throughput, double busy, double queue,
                            double acquisitionMeanMillis, double leaseMeanMillis, double responseMeanMillis,
                            double responseP99Millis, int plateauEstimate, int optimumEstimate, String state) {
    }

    /**
     * The outcome of one phase. The response times and {@code committedClientSeconds} cover the committed transactions,
     * the request times these and the failed requests. The last five components describe how many transactions each
     * client thread committed ({@code fairness} is Jain's index).
     */
    public record PhaseSummary(int phase, int clients, double seconds, double meanPoolSize,
                               double steadyPoolSize, double connectionSeconds, double throughput,
                               double steadyThroughput, double responseMeanMillis, double responseP50Millis,
                               double responseP99Millis, double responseP999Millis, double acquisitionMeanMillis,
                               long committed, long failures, double committedClientSeconds,
                               double failedClientSeconds, double requestP99Millis, double requestP999Millis,
                               int clientThreads, long threadCommittedMin, double threadCommittedMedian,
                               long threadCommittedMax, double fairness) {
    }

    /** The outcome of a run. */
    public record Result(List<WindowRow> windows, List<PhaseSummary> phases, long committed, long failures,
                         long retries, Map<String, Long> failureTypes) {
    }

    private final Database database;
    private final String poolId;
    private final Workloads.Prepared workload;
    private final Supplier<ScalingPolicy> policy;
    private final PolicyConnectionAcquisitionStrategy.Config config;
    private final List<Phase> profile;
    private final boolean fairGate;
    private final long seed;

    public LiveConcurrencyRun(Database database, String poolId, Workloads.Prepared workload,
                              Supplier<ScalingPolicy> policy, PolicyConnectionAcquisitionStrategy.Config config,
                              List<Phase> profile, boolean fairGate, long seed) {
        this.database = database;
        this.poolId = poolId;
        this.workload = workload;
        this.policy = policy;
        this.config = config;
        this.profile = profile;
        this.fairGate = fairGate;
        this.seed = seed;
    }

    public Result run() throws Exception {
        Recorder windowResponse = new Recorder(3);
        ClosedLoopClients clients = new ClosedLoopClients(workload.transaction(), profile,
                fairGate ? ClosedLoopClients.GATE_THREADS_PER_CLIENT : 0, seed,
                windowResponse::recordValue);
        List<WindowRow> windows = Collections.synchronizedList(new ArrayList<>());
        long startNanos = System.nanoTime();
        Histogram[] recycled = new Histogram[1];
        java.util.function.Consumer<PolicyConnectionAcquisitionStrategy.Decision> listener = decision -> {
                    recycled[0] = windowResponse.getIntervalHistogram(recycled[0]);
                    WindowSample s = decision.sample();
                    ScalingPolicy p = currentPolicy[0];
                    windows.add(new WindowRow((decision.nanoTime() - startNanos) / 1e9, clients.phase(),
                            clients.clients(), s.poolSize(), decision.targetSize(), decision.openConnections(),
                            s.throughput(), s.busyConnections(), s.queueLength(), s.meanAcquisitionNanos() / 1e6,
                            s.leaseNanos() / 1e6,
                            recycled[0].getTotalCount() == 0 ? Double.NaN : recycled[0].getMean() / 1e6,
                            recycled[0].getTotalCount() == 0 ? Double.NaN
                                    : recycled[0].getValueAtPercentile(99) / 1e6,
                            plateauEstimate(p), optimumEstimate(p), p == null ? "" : p.state()));
                };
        PolicyPool pool = PolicyPool.open(database, poolId, config, policy, listener, ACQUISITION_TIMEOUT_MILLIS);
        currentPolicy[0] = pool.policy();
        try {
            double[] seconds = clients.run(pool.dataSource());
            pool.stopDecisions();

            List<WindowRow> snapshot;
            synchronized (windows) {
                snapshot = new ArrayList<>(windows);
            }
            List<PhaseSummary> phases = new ArrayList<>();
            for (int p = 0; p < profile.size(); p++) {
                phases.add(summarize(p, seconds[p], snapshot, clients.logs().get(p)));
            }
            return new Result(snapshot, phases, clients.committed(), clients.failures(), workload.retries().getAsLong(),
                    clients.failureTypes());
        } finally {
            pool.close();
        }
    }

    // The listener runs on the strategy's thread and needs the policy the factory created.
    private final ScalingPolicy[] currentPolicy = new ScalingPolicy[1];

    private PhaseSummary summarize(int p, double seconds, List<WindowRow> windows, ClosedLoopClients.PhaseLog log) {
        List<WindowRow> inPhase = windows.stream().filter(w -> w.phase() == p).toList();
        double meanPool = inPhase.stream().mapToInt(WindowRow::poolSize).average().orElse(Double.NaN);
        List<WindowRow> steady = inPhase.subList(inPhase.size() / 2, inPhase.size());
        double steadyPool = steady.stream().mapToInt(WindowRow::poolSize).average().orElse(Double.NaN);
        double steadyThroughput = steady.stream().mapToDouble(WindowRow::throughput).average().orElse(Double.NaN);
        double windowSeconds = config.windowMillis() / 1000.0;
        double connectionSeconds = inPhase.stream()
                .mapToDouble(w -> (w.openConnections() >= 0 ? w.openConnections() : w.poolSize()) * windowSeconds)
                .sum();
        long committed = log.committed();
        long[] perThread = log.committedPerThread();
        int middle = perThread.length / 2;
        double median = perThread.length % 2 == 1 ? perThread[middle] : (perThread[middle - 1] + perThread[middle]) / 2.0;
        return new PhaseSummary(p, profile.get(p).clients(), seconds, meanPool, steadyPool, connectionSeconds,
                committed / seconds, steadyThroughput,
                committed == 0 ? Double.NaN : log.response().getMean() / 1e6,
                percentileMillis(log.response(), 50), percentileMillis(log.response(), 99),
                percentileMillis(log.response(), 99.9),
                committed == 0 ? Double.NaN : log.acquisitionNanos() / 1e6 / committed, committed, log.failures(),
                log.committedClientSeconds(), log.failedClientSeconds(), percentileMillis(log.request(), 99),
                percentileMillis(log.request(), 99.9), log.threads(), perThread[0], median,
                perThread[perThread.length - 1], log.fairness());
    }

    private static double percentileMillis(Histogram histogram, double percentile) {
        return histogram.getTotalCount() == 0 ? Double.NaN : histogram.getValueAtPercentile(percentile) / 1e6;
    }

    private static int plateauEstimate(ScalingPolicy named) {
        ScalingPolicy policy = Policies.unwrap(named);
        if (policy instanceof UslPlateauController c) {
            return c.lastEstimatedPlateauStart();
        }
        if (policy instanceof UslResponseTimeController c) {
            return c.lastEstimatedPlateauStart();
        }
        if (policy instanceof GeneticPoolSizePolicy g) {
            return g.heldSize();
        }
        return -1;
    }

    private static int optimumEstimate(ScalingPolicy named) {
        ScalingPolicy policy = Policies.unwrap(named);
        if (policy instanceof UslPlateauController c) {
            return c.lastEstimatedOptimum();
        }
        if (policy instanceof UslResponseTimeController c) {
            return c.lastEstimatedOptimum();
        }
        if (policy instanceof UslAutoScalingController c) {
            return c.lastEstimatedOptimum();
        }
        return -1;
    }
}
