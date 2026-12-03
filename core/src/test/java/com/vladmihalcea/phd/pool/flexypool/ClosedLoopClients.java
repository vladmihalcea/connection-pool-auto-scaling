package com.vladmihalcea.phd.pool.flexypool;

import com.vladmihalcea.phd.pool.common.util.Workloads;
import org.HdrHistogram.ConcurrentHistogram;
import org.HdrHistogram.Histogram;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;

/**
 * The closed-loop clients of a live run: threads that borrow a connection, run one transaction, return the connection,
 * and start again without think time, while the number of active clients follows a profile of phases.
 *
 * <p>Every request is timed from the call for a connection, and it counts for the phase in which it started. A request
 * that fails (an acquisition that timed out after its retries, or a failed transaction) is timed as well: in a closed
 * loop, a failed request costs its client the whole wait, so the response times of the committed transactions alone show
 * a starved pool as a fast one. {@link PhaseLog} therefore keeps the client time spent in both, the response times with
 * and without the failed requests, and the transactions of every client thread.
 *
 * <p>With a gate, {@value #GATE_THREADS_PER_CLIENT} threads per client pass a fair {@link ClientGate} that admits as
 * many as the phase has clients. The offered load stays the same, but a thread that has returned its connection queues
 * again behind the others, as separate users would, so it cannot take the connection back at once. More threads than
 * permits are what makes the gate bind; with one thread per client it orders nothing, which the hand-off experiment uses
 * as its control.
 *
 * @author Vlad Mihalcea
 */
public final class ClosedLoopClients {

    /** The threads per admitted client behind a fair gate. */
    public static final int GATE_THREADS_PER_CLIENT = 2;

    /** What the clients measured in one phase. */
    public static final class PhaseLog {

        private final int threads;
        private final Histogram response = new ConcurrentHistogram(3);
        private final Histogram request = new ConcurrentHistogram(3);
        private final LongAdder responseNanos = new LongAdder();
        private final LongAdder failedNanos = new LongAdder();
        private final LongAdder acquisitionNanos = new LongAdder();
        private final LongAdder committed = new LongAdder();
        private final LongAdder failures = new LongAdder();
        private final AtomicLongArray committedByThread;

        private PhaseLog(int threads, int maxThreads) {
            this.threads = threads;
            this.committedByThread = new AtomicLongArray(maxThreads);
        }

        /** The response times of the committed transactions. */
        public Histogram response() {
            return response;
        }

        /** The times of all requests: the committed transactions and the failed requests. */
        public Histogram request() {
            return request;
        }

        /** The client time spent in committed transactions, their waits for a connection included. */
        public double committedClientSeconds() {
            return responseNanos.sum() / 1e9;
        }

        /** The client time spent in failed requests. */
        public double failedClientSeconds() {
            return failedNanos.sum() / 1e9;
        }

        public long acquisitionNanos() {
            return acquisitionNanos.sum();
        }

        public long committed() {
            return committed.sum();
        }

        public long failures() {
            return failures.sum();
        }

        /** The threads that ran in the phase: its clients, or, behind a gate, the threads per client times as many. */
        public int threads() {
            return threads;
        }

        /** The transactions each thread of the phase committed, in ascending order. */
        public long[] committedPerThread() {
            long[] counts = new long[threads];
            for (int i = 0; i < threads; i++) {
                counts[i] = committedByThread.get(i);
            }
            Arrays.sort(counts);
            return counts;
        }

        /** Jain's fairness index of {@link #committedPerThread()}: 1 if every thread committed the same number. */
        public double fairness() {
            double sum = 0;
            double squares = 0;
            for (long count : committedPerThread()) {
                sum += count;
                squares += (double) count * count;
            }
            return squares == 0 ? Double.NaN : sum * sum / (threads * squares);
        }
    }

    private final Workloads.Transaction transaction;
    private final List<LiveConcurrencyRun.Phase> profile;
    private final int gateThreadsPerClient;
    private final ClientGate gate;
    private final long seed;
    private final LongConsumer responseListener;
    private final int maxThreads;
    private final List<PhaseLog> logs = new ArrayList<>();
    private final Map<String, LongAdder> failureTypes = new ConcurrentHashMap<>();

    private volatile int phase;
    private volatile boolean stop;

    /**
     * @param transaction          one transaction of the workload
     * @param profile              the phases
     * @param gateThreadsPerClient the threads per client behind a fair gate (see the class comment), or 0 for no gate
     * @param seed                 the seed of the clients' inputs
     * @param responseListener     receives the response time of every committed transaction, in nanoseconds
     */
    public ClosedLoopClients(Workloads.Transaction transaction, List<LiveConcurrencyRun.Phase> profile,
                             int gateThreadsPerClient, long seed, LongConsumer responseListener) {
        this.transaction = transaction;
        this.profile = profile;
        this.gateThreadsPerClient = gateThreadsPerClient;
        this.gate = gateThreadsPerClient > 0 ? new ClientGate(profile.getFirst().clients()) : null;
        this.seed = seed;
        this.responseListener = responseListener;
        this.maxThreads = profile.stream().mapToInt(p -> threads(p.clients())).max().orElse(1);
        for (LiveConcurrencyRun.Phase p : profile) {
            logs.add(new PhaseLog(threads(p.clients()), maxThreads));
        }
    }

    private int threads(int clients) {
        return gate == null ? clients : gateThreadsPerClient * clients;
    }

    /** The index of the current phase. */
    public int phase() {
        return phase;
    }

    /** The clients of the current phase. */
    public int clients() {
        return profile.get(phase).clients();
    }

    /**
     * Runs the whole profile against {@code dataSource} and returns the length of every phase in seconds.
     */
    public double[] run(DataSource dataSource) throws InterruptedException {
        List<Thread> threads = new ArrayList<>(maxThreads);
        double[] seconds = new double[profile.size()];
        try {
            for (int t = 0; t < maxThreads; t++) {
                int index = t;
                threads.add(Thread.ofPlatform().daemon().name("client-" + t).start(() -> loop(index, dataSource)));
            }
            for (int p = 0; p < profile.size(); p++) {
                phase = p;
                if (gate != null) {
                    gate.setPermits(profile.get(p).clients());
                }
                long start = System.nanoTime();
                Thread.sleep(profile.get(p).millis());
                seconds[p] = (System.nanoTime() - start) / 1e9;
            }
        } finally {
            stop = true;
        }
        for (Thread thread : threads) {
            thread.join(30_000);
        }
        return seconds;
    }

    private void loop(int index, DataSource dataSource) {
        SplittableRandom random = new SplittableRandom(seed * 10_007L + index);
        while (!stop) {
            if (index >= logs.get(phase).threads()) {
                LockSupport.parkNanos(5_000_000L);
                continue;
            }
            if (gate == null) {
                request(index, dataSource, random);
                continue;
            }
            gate.acquireUninterruptibly();
            try {
                if (!stop) {
                    request(index, dataSource, random);
                }
            } finally {
                gate.release();
            }
        }
    }

    private void request(int index, DataSource dataSource, SplittableRandom random) {
        PhaseLog log = logs.get(phase);
        long start = System.nanoTime();
        try (Connection connection = dataSource.getConnection()) {
            log.acquisitionNanos.add(System.nanoTime() - start);
            transaction.run(connection, random);
        } catch (Exception e) {
            long elapsed = System.nanoTime() - start;
            log.failures.increment();
            log.failedNanos.add(elapsed);
            log.request.recordValue(elapsed);
            failureTypes.computeIfAbsent(failureType(e), k -> new LongAdder()).increment();
            return;
        }
        long response = System.nanoTime() - start;
        responseListener.accept(response);
        log.response.recordValue(response);
        log.request.recordValue(response);
        log.responseNanos.add(response);
        log.committed.increment();
        log.committedByThread.incrementAndGet(index);
    }

    /** What the clients measured, one log per phase. */
    public List<PhaseLog> logs() {
        return logs;
    }

    public long committed() {
        return logs.stream().mapToLong(PhaseLog::committed).sum();
    }

    public long failures() {
        return logs.stream().mapToLong(PhaseLog::failures).sum();
    }

    /** The failed requests by the type of their exception. */
    public Map<String, Long> failureTypes() {
        Map<String, Long> types = new TreeMap<>();
        failureTypes.forEach((type, count) -> types.put(type, count.sum()));
        return types;
    }

    /** The exception class, with the SQL state for an {@link SQLException}, for example {@code SQLException[40001]}. */
    private static String failureType(Exception e) {
        Throwable root = e;
        while (root.getCause() != null && !(root instanceof SQLException)) {
            root = root.getCause();
        }
        String name = root.getClass().getSimpleName();
        return root instanceof SQLException sql && sql.getSQLState() != null ? name + "[" + sql.getSQLState() + "]" : name;
    }
}
