package com.vladmihalcea.phd.pool.controller;

/**
 * A model-free policy that searches for a pool size and then holds it, so its search can be restarted from the outside
 * ({@link RestartOnLoadChange}).
 *
 * @author Vlad Mihalcea
 */
public interface SearchPolicy extends ScalingPolicy {

    /**
     * Forgets what the search has measured and starts it again.
     *
     * @param currentSize the pool size in effect
     * @return the first size of the new search
     */
    int restartSearch(int currentSize);
}
