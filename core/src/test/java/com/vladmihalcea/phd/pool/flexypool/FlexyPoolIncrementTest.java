package com.vladmihalcea.phd.pool.flexypool;

import com.vladmihalcea.flexypool.adaptor.HikariCPPoolAdapter;
import com.vladmihalcea.phd.pool.controller.Policies;
import com.vladmihalcea.phd.pool.usl.SizingTarget;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FlexyPool's own increment strategy as a live baseline, on HikariCP with stub connections: slow acquisitions grow the
 * pool many times per window up to the cap, and it never shrinks, while the {@code reactive} policy adds at most one
 * connection per window under the same load.
 *
 * @author Vlad Mihalcea
 */
public class FlexyPoolIncrementTest {

    private static final int MAX = 12;

    /** The pool sizes at the end of the windows, with 24 clients that hold a connection for 10 ms. */
    private static List<Integer> sizes(String policyId) throws Exception {
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        HikariConfig hikari = new HikariConfig();
        hikari.setDataSource(new StubDataSource());
        hikari.setMaximumPoolSize(2);
        hikari.setConnectionTimeout(5_000);
        HikariDataSource target = new HikariDataSource(hikari);
        ClosedLoopClients clients = new ClosedLoopClients((connection, random) -> {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new SQLException(e);
            }
        }, List.of(new LiveConcurrencyRun.Phase(24, 1_200)), 0, 1L, nanos -> { });
        try (PolicyPool pool = PolicyPool.wrap(target, HikariCPPoolAdapter.FACTORY, target::close, "hikari",
                new PolicyConnectionAcquisitionStrategy.Config(2, MAX, 2, 200L, 2, true),
                () -> Policies.create(policyId, 2, MAX, SizingTarget.DEFAULT, 1L, 2_000_000L),
                decision -> sizes.add(target.getMaximumPoolSize()))) {
            clients.run(pool.dataSource());
        }
        return sizes;
    }

    @Test
    public void growsOnSlowAcquisitionsAndNeverShrinks() throws Exception {
        List<Integer> sizes = sizes("flexypool-increment");
        assertTrue(sizes.size() >= 3, "windows " + sizes);
        assertEquals(MAX, sizes.getLast());
        assertTrue(sizes.get(1) > 4, "more than one connection per window: " + sizes);
        for (int i = 1; i < sizes.size(); i++) {
            assertTrue(sizes.get(i) >= sizes.get(i - 1), sizes.toString());
        }
    }

    @Test
    public void theReactivePolicyAddsAtMostOneConnectionPerWindow() throws Exception {
        List<Integer> sizes = sizes("reactive");
        for (int i = 1; i < sizes.size(); i++) {
            assertTrue(sizes.get(i) - sizes.get(i - 1) <= 1, sizes.toString());
        }
        assertTrue(sizes.getLast() > 2, sizes.toString());
    }
}
