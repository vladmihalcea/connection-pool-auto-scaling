package com.vladmihalcea.phd.pool.flexypool;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The closed-loop clients on a real HikariCP pool with stub connections: the client time adds up, a failed request is
 * timed, the phases change the number of clients, and behind the fair gate every client thread gets its share of a pool
 * much smaller than the number of clients.
 *
 * @author Vlad Mihalcea
 */
public class ClosedLoopClientsTest {

    private static HikariDataSource pool(int size) {
        HikariConfig config = new HikariConfig();
        config.setDataSource(new StubDataSource());
        config.setMaximumPoolSize(size);
        config.setConnectionTimeout(10_000);
        return new HikariDataSource(config);
    }

    @Test
    public void theClientTimeOfAPhaseIsItsClientsTimesItsLength() throws Exception {
        ClosedLoopClients clients = new ClosedLoopClients((connection, random) -> sleep(2),
                LiveConcurrencyRun.parseProfile("4:1,12:1"), 0, 1L, nanos -> { });
        double[] seconds;
        try (HikariDataSource pool = pool(4)) {
            seconds = clients.run(pool);
        }
        for (int p = 0; p < 2; p++) {
            ClosedLoopClients.PhaseLog log = clients.logs().get(p);
            int count = p == 0 ? 4 : 12;
            assertEquals(count, log.threads());
            assertEquals(0, log.failures());
            assertEquals(count * seconds[p], log.committedClientSeconds(), 0.15 * count * seconds[p], "phase " + p);
            assertEquals(log.committed(), log.response().getTotalCount());
            assertTrue(log.committedPerThread().length == count && log.fairness() <= 1.0);
        }
    }

    @Test
    public void aFailedRequestIsTimedAndCountedApart() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ClosedLoopClients clients = new ClosedLoopClients((connection, random) -> {
            if (calls.incrementAndGet() % 4 == 0) {
                sleep(20);
                throw new SQLException("stub", "40001");
            }
            sleep(2);
        }, List.of(new LiveConcurrencyRun.Phase(4, 1_000)), 0, 1L, nanos -> { });
        try (HikariDataSource pool = pool(4)) {
            clients.run(pool);
        }
        ClosedLoopClients.PhaseLog log = clients.logs().getFirst();
        assertTrue(log.failures() > 0);
        assertEquals(log.failures(), clients.failureTypes().get("SQLException[40001]"));
        assertEquals(log.committed() + log.failures(), log.request().getTotalCount());
        assertTrue(log.failedClientSeconds() >= 0.019 * log.failures(), log.failedClientSeconds() + " s");
        assertTrue(log.request().getValueAtPercentile(99) > log.response().getValueAtPercentile(50));
    }

    @Test
    public void behindTheFairGateNoClientStarves() throws Exception {
        ClosedLoopClients clients = new ClosedLoopClients((connection, random) -> sleep(2),
                List.of(new LiveConcurrencyRun.Phase(32, 2_000)), ClosedLoopClients.GATE_THREADS_PER_CLIENT, 1L,
                nanos -> { });
        try (HikariDataSource pool = pool(2)) {
            clients.run(pool);
        }
        ClosedLoopClients.PhaseLog log = clients.logs().getFirst();
        assertEquals(32 * ClosedLoopClients.GATE_THREADS_PER_CLIENT, log.threads());
        assertEquals(0, log.failures());
        assertTrue(log.committedPerThread()[0] > 0, "a client thread committed nothing");
        assertTrue(log.fairness() > 0.9, "fairness " + log.fairness());
    }

    @Test
    public void theGateSuffixBelongsToTheRunNotToThePolicy() {
        assertTrue(LiveConcurrencyRun.fairGate("usl-plateau@nstar@gate:fair"));
        assertEquals("usl-plateau@nstar", LiveConcurrencyRun.policyId("usl-plateau@nstar@gate:fair"));
        assertFalse(LiveConcurrencyRun.fairGate("static-96"));
        assertEquals("static-96", LiveConcurrencyRun.policyId("static-96"));
    }

    private static void sleep(long millis) throws SQLException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException(e);
        }
    }
}
