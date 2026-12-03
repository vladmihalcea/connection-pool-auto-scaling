package com.vladmihalcea.phd.pool.controller;

/**
 * Restarts a {@link SearchPolicy} when the offered load changes, the id suffix {@code @restart:load} of
 * {@link Policies}.
 * <p>
 * On their own, hill climbing leaves its settled size only when the throughput drops by 25%, and the genetic search only
 * when it moves by 25% at the size it holds. A pool that is already full shows neither when more clients queue for it:
 * the throughput stays that of the full pool. In the Hostner live runs, which start with 8 clients, both policies
 * therefore stayed at the size they had found for 8 clients when 32 and then 128 arrived. The USL controllers do see
 * such a change, since they read the wait queue; this wrapper gives the search policies the same signal.
 * <p>
 * The offered load is the number of requests that hold or wait for a connection, which a closed loop without think time
 * keeps at the number of its clients whatever the pool size. The search restarts when the load has been more than
 * {@link #THRESHOLD} away from the load at the start of the current search for {@link #WINDOWS} windows in a row, the
 * threshold and the count that both policies already use for the throughput. The load is also checked while a search
 * runs, so a search does not mix sizes measured under two loads. A window without occupancy data never restarts.
 *
 * @author Vlad Mihalcea
 */
public final class RestartOnLoadChange implements ScalingPolicy {

    /** The relative change of the offered load that counts as a change. */
    static final double THRESHOLD = 0.25;

    /** The number of windows in a row the change must last. */
    static final int WINDOWS = 2;

    private final SearchPolicy search;
    private double searchLoad = Double.NaN;
    private int strikes;
    private int restarts;

    public RestartOnLoadChange(SearchPolicy search) {
        this.search = search;
    }

    @Override
    public int decide(WindowSample sample) {
        if (sample.hasOccupancy()) {
            double load = sample.busyConnections() + sample.queueLength();
            if (Double.isNaN(searchLoad)) {
                searchLoad = load;
            } else if (Math.abs(load - searchLoad) > THRESHOLD * Math.max(1.0, searchLoad)) {
                if (++strikes >= WINDOWS) {
                    strikes = 0;
                    searchLoad = load;
                    restarts++;
                    return search.restartSearch(sample.poolSize());
                }
            } else {
                strikes = 0;
            }
        }
        return search.decide(sample);
    }

    @Override
    public void reset() {
        search.reset();
        searchLoad = Double.NaN;
        strikes = 0;
        restarts = 0;
    }

    @Override
    public String id() {
        return search.id();
    }

    @Override
    public String state() {
        return search.state();
    }

    /** The policy whose search this wrapper restarts. */
    public SearchPolicy search() {
        return search;
    }

    /** How many times a change of the load restarted the search. */
    public int restarts() {
        return restarts;
    }
}
