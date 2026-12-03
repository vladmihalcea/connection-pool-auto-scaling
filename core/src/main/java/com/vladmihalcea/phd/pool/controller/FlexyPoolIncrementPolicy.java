package com.vladmihalcea.phd.pool.controller;

/**
 * FlexyPool's own {@code IncrementPoolOnTimeoutConnectionAcquisitionStrategy} as a baseline, the policy id
 * {@code flexypool-increment}.
 * <p>
 * FlexyPool resizes the pool on the acquisition path, not once per window: every acquisition that takes longer than the
 * threshold, or times out, adds one connection, unless another request has added one since this request arrived. So the
 * pool can grow many times per second, and it never shrinks. {@link ReactiveTimeoutPolicy}, by contrast, adds at most one
 * connection per window. This policy never changes the size itself; it carries the settings from which
 * {@code PolicyConnectionAcquisitionStrategy} installs FlexyPool's strategy, and its windows only record what that
 * strategy does. In the simulator, which has no acquisitions, it does nothing.
 *
 * @author Vlad Mihalcea
 */
public final class FlexyPoolIncrementPolicy implements ScalingPolicy {

    public static final String ID = "flexypool-increment";

    private final int maxSize;
    private final int thresholdMillis;

    /**
     * @param maxSize        the size up to which FlexyPool grows the pool
     * @param thresholdNanos the acquisition time above which it adds a connection; FlexyPool compares whole milliseconds
     */
    public FlexyPoolIncrementPolicy(int maxSize, long thresholdNanos) {
        this.maxSize = maxSize;
        this.thresholdMillis = (int) Math.min(Integer.MAX_VALUE, thresholdNanos / 1_000_000L);
    }

    @Override
    public int decide(WindowSample sample) {
        return sample.poolSize();
    }

    @Override
    public String id() {
        return ID;
    }

    public int maxSize() {
        return maxSize;
    }

    public int thresholdMillis() {
        return thresholdMillis;
    }
}
