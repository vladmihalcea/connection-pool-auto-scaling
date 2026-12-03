package com.vladmihalcea.phd.pool.controller;

import com.vladmihalcea.phd.pool.sim.PolicyRunner;
import com.vladmihalcea.phd.pool.sim.SimulatedSystem;
import com.vladmihalcea.phd.pool.usl.SizingTarget;
import com.vladmihalcea.phd.pool.usl.UslModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The policy ids: every suffix reaches the policy it applies to and is rejected elsewhere, the full id stays the name of
 * the series, and the plateau controller aimed at {@code N*} differs from the default one by its target alone.
 *
 * @author Vlad Mihalcea
 */
public class PoliciesTest {

    private static ScalingPolicy create(String id) {
        return Policies.create(id, 2, 96, SizingTarget.DEFAULT, 7L, 2_000_000L);
    }

    @Test
    public void everyIdOfTheLiveBlocksIsKnownAndKeepsItsName() {
        for (String id : List.of("static-10", "usl-plateau", "usl-plateau@nstar", "usl-response-time@eps:0.01",
                "usl-plateau@drift:rescale", "hill-climb@restart:load", "genetic@restart:load",
                "genetic@eps:0.05@restart:load", "flexypool-increment")) {
            assertEquals(id, create(id).id());
        }
        Policies.ADAPTIVE.forEach(PoliciesTest::create);
        assertInstanceOf(GeneticPoolSizePolicy.class, Policies.unwrap(create("genetic@restart:load")));
        assertInstanceOf(ThroughputProbePolicy.class, Policies.unwrap(create("hill-climb@restart:load")));
        assertInstanceOf(UslPlateauController.class, Policies.unwrap(create("usl-plateau@nstar")));
    }

    @Test
    public void suffixesAreRejectedWhereTheyDoNotApply() {
        assertThrows(IllegalArgumentException.class, () -> create("usl-plateau@restart:load"));
        assertThrows(IllegalArgumentException.class, () -> create("static-10@restart:load"));
        assertThrows(IllegalArgumentException.class, () -> create("genetic@drift:rescale"));
        assertThrows(IllegalArgumentException.class, () -> create("no-such-policy"));
    }

    @Test
    public void flexyPoolsStrategyIsConfiguredInWholeMillisecondsAndNeverResizesFromTheWindow() {
        FlexyPoolIncrementPolicy policy =
                assertInstanceOf(FlexyPoolIncrementPolicy.class, Policies.unwrap(create("flexypool-increment")));
        assertEquals(96, policy.maxSize());
        assertEquals(2, policy.thresholdMillis());
        assertEquals(17, policy.decide(new WindowSample(17, 100, 5e9, 50, 17)));
    }

    @Test
    public void thePlateauControllerAimedAtTheOptimumSettlesThere() {
        // N* = 44 on a contention-dominated curve, so the point of diminishing returns lies well below it.
        UslModel truth = new UslModel(1500, 0.15, (1 - 0.15) / (44.5 * 44.5));
        int target = SizingTarget.DEFAULT.poolSize(truth, 96);
        double optimum = settle(create("usl-plateau@nstar"), truth);
        double plateau = settle(create("usl-plateau"), truth);
        assertTrue(Math.abs(optimum - truth.optimalPoolSize()) <= 4, "N* " + truth.optimalPoolSize() + ", " + optimum);
        assertTrue(Math.abs(plateau - target) <= 4, "target " + target + ", settled at " + plateau);
        assertTrue(plateau < optimum - 4, plateau + " vs " + optimum);
    }

    private static double settle(ScalingPolicy policy, UslModel truth) {
        policy.reset();
        SimulatedSystem system = new SimulatedSystem(truth, 128, 0.0, 3L);
        return PolicyRunner.steadyStatePoolSize(PolicyRunner.run(policy, system, 2, 100, -1, null), 30);
    }
}
