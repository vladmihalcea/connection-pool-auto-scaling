package com.vladmihalcea.phd.pool.flexypool;

import java.util.concurrent.Semaphore;

/**
 * A fair semaphore whose number of permits can be set, so it admits exactly the clients of the current load level, in the
 * order in which they arrive.
 * <p>
 * It orders the clients only while more threads than permits compete for it. With as many threads as permits, every
 * thread passes at once, and a client that returns a connection can take it back before a client that waits in the pool.
 *
 * @author Vlad Mihalcea
 */
public final class ClientGate extends Semaphore {

    private int permits;

    public ClientGate(int permits) {
        super(permits, true);
        this.permits = permits;
    }

    public synchronized void setPermits(int target) {
        if (target > permits) {
            release(target - permits);
        } else if (target < permits) {
            reducePermits(permits - target);
        }
        permits = target;
    }
}
