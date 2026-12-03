package com.vladmihalcea.phd.pool.controller;

import com.vladmihalcea.phd.pool.sim.SimulatedSystem;
import com.vladmihalcea.phd.pool.usl.SizingTarget;
import com.vladmihalcea.phd.pool.usl.UslModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Why the search policies need the trigger, on the simulator: the client profile of the live runs (8, 32, 128, 64, and
 * 16 clients). Without it, hill climbing keeps the size it found for 8 clients when 128 queue, and so does the genetic
 * search when it holds a size close to the 8 clients; with it, both search again at every change of the clients and at
 * no other time.
 *
 * @author Vlad Mihalcea
 */
public class RestartOnLoadChangeTest {

    // N* = 44; 8 clients reach under half of the peak throughput.
    private static final UslModel TRUTH = new UslModel(1500, 0.01, 0.0005);
    private static final int[] CLIENTS = {8, 32, 128, 64, 16};
    private static final int WINDOWS_PER_PHASE = 120;

    private static ScalingPolicy create(String id) {
        return Policies.create(id, 2, 96, SizingTarget.DEFAULT, 5L, 0);
    }

    /** The pool size at the end of every phase. */
    private static int[] run(ScalingPolicy policy, double noise) {
        policy.reset();
        SimulatedSystem system = new SimulatedSystem(TRUTH, CLIENTS[0], noise, 11L);
        int[] ends = new int[CLIENTS.length];
        int size = 2;
        for (int p = 0; p < CLIENTS.length; p++) {
            system.setClientThreads(CLIENTS[p]);
            for (int w = 0; w < WINDOWS_PER_PHASE; w++) {
                size = policy.decide(system.sample(size));
            }
            ends[p] = size;
        }
        return ends;
    }

    @Test
    public void withoutTheTriggerHillClimbingKeepsTheSizeOfTheFirstPhase() {
        int[] ends = run(create("hill-climb"), 0.0);
        assertEquals(ends[0], ends[2], "at 128 clients");
        assertTrue(ends[2] <= 12, "settled at " + ends[2]);
    }

    @Test
    public void aFullPoolShowsTheGeneticSearchNoChangeWhenMoreClientsQueue() {
        SimulatedSystem system = new SimulatedSystem(TRUTH, 8, 0.0, 11L);
        // At most 9 connections, so the search ends on a size that 8 clients fill.
        GeneticPoolSizePolicy genetic = new GeneticPoolSizePolicy(GeneticPoolSizePolicy.Config.defaults(2, 9));
        RestartOnLoadChange restarting =
                new RestartOnLoadChange(new GeneticPoolSizePolicy(GeneticPoolSizePolicy.Config.defaults(2, 9)));
        for (ScalingPolicy policy : new ScalingPolicy[]{genetic, restarting}) {
            system.setClientThreads(8);
            int size = 2;
            for (int w = 0; w < 2 * WINDOWS_PER_PHASE; w++) {
                system.setClientThreads(w < WINDOWS_PER_PHASE ? 8 : 128);
                size = policy.decide(system.sample(size));
            }
        }
        assertEquals(1, genetic.searches(), "the genetic search alone does not see the 128 clients");
        assertEquals(1, restarting.restarts());
    }

    @Test
    public void withTheTriggerTheSearchesFollowTheClients() {
        for (String id : new String[]{"hill-climb@restart:load", "genetic@restart:load"}) {
            int[] ends = run(create(id), 0.0);
            assertTrue(ends[2] >= 20, id + " at 128 clients settled at " + ends[2]);
            assertTrue(ends[4] < ends[2], id + " gives connections back at 16 clients: " + ends[4] + " vs " + ends[2]);
        }
    }

    @Test
    public void theSearchRestartsOncePerChangeOfTheClientsAndNotOnNoise() {
        for (SearchPolicy search : new SearchPolicy[]{new ThroughputProbePolicy(2, 96),
                new GeneticPoolSizePolicy(GeneticPoolSizePolicy.Config.defaults(2, 96))}) {
            RestartOnLoadChange policy = new RestartOnLoadChange(search);
            run(policy, 0.05);
            assertEquals(CLIENTS.length - 1, policy.restarts(), search.id());
        }
    }

    @Test
    public void aWindowWithoutOccupancyNeverRestarts() {
        RestartOnLoadChange policy = new RestartOnLoadChange(new ThroughputProbePolicy(2, 96));
        for (int w = 0; w < 20; w++) {
            policy.decide(new WindowSample(10, 1000, 0, w % 2 == 0 ? 0 : 500));
        }
        assertEquals(0, policy.restarts());
    }
}
