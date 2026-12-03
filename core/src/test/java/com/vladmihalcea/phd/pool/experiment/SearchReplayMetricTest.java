package com.vladmihalcea.phd.pool.experiment;

import com.vladmihalcea.phd.pool.report.ThroughputData;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The settled metric of the search replay: near-peak throughput alone does not pass it, a pool much larger than the start
 * of the plateau fails, one probe in ten windows is allowed, and the sizes measured before are counted once.
 *
 * @author Vlad Mihalcea
 */
public class SearchReplayMetricTest {

    // Rises to 95% of the best at 20 connections, then stays flat to 96.
    private static final ThroughputData.Curve CURVE = new ThroughputData.Curve("pool", "workload",
            new double[]{1, 10, 20, 40, 96}, new double[]{50, 500, 950, 1000, 1000});

    private static int[] sizes(int... prefix) {
        int[] sizes = Arrays.copyOf(prefix, 40);
        Arrays.fill(sizes, prefix.length, sizes.length, prefix[prefix.length - 1]);
        return sizes;
    }

    private static SearchReplayExperimentTest.Settled settled(int... prefix) {
        return SearchReplayExperimentTest.settled(CURVE, sizes(prefix), 1000, 1.5 * 20);
    }

    @Test
    public void thePlateauStartIsTheSmallestSizeWithinTheTolerance() {
        assertEquals(20, SearchReplayExperimentTest.measuredPlateau(CURVE, 1000, 0.05));
        assertEquals(40, SearchReplayExperimentTest.measuredPlateau(CURVE, 1000, 0.01));
    }

    @Test
    public void aPoolFixedAtTheLargestSizeNeverSettles() {
        assertEquals(new SearchReplayExperimentTest.Settled(-1, -1), settled(96));
    }

    @Test
    public void countsTheDistinctSizesMeasuredBefore() {
        // 1, 40, 40, 10 are measured before the run holds 22 connections.
        assertEquals(new SearchReplayExperimentTest.Settled(4, 3), settled(1, 40, 40, 10, 22));
        assertEquals(new SearchReplayExperimentTest.Settled(0, 0), settled(20));
    }

    @Test
    public void aStarvedPoolNeverSettlesAndOneProbeIsAllowed() {
        assertEquals(new SearchReplayExperimentTest.Settled(-1, -1), settled(10));
        assertEquals(new SearchReplayExperimentTest.Settled(1, 1), settled(1, 22, 22, 22, 96, 22));
    }
}
