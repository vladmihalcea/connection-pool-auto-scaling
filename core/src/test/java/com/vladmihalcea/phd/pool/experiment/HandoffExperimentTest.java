package com.vladmihalcea.phd.pool.experiment;

import com.vladmihalcea.phd.pool.flexypool.ClosedLoopClients;
import com.vladmihalcea.phd.pool.flexypool.LiveConcurrencyRun;
import com.vladmihalcea.phd.pool.flexypool.StubDataSource;
import com.vladmihalcea.phd.pool.util.CsvWriter;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.agroal.api.AgroalDataSource;
import io.agroal.api.configuration.supplier.AgroalDataSourceConfigurationSupplier;
import org.apache.commons.dbcp2.BasicDataSource;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Why a small pool starves some of its closed-loop clients: the pools hand a returned connection to whoever asks first,
 * which without think time is often the client that has just returned it. The experiment needs no database. The
 * connections are stubs, a transaction holds one for a fixed time, and the pool is so large that a first-come,
 * first-served queue would make every client wait {@code (M - N) / X}, far below the acquisition timeout. Any timeout is
 * then the pool's hand-off, not the load.
 *
 * <p>Three variants per pool and number of clients {@code M}: no gate, the live runs; a fair gate with one thread per
 * client, which admits every thread and so orders nothing, the control; and a fair gate with two threads per client
 * ({@link ClosedLoopClients}), where a client that returns a connection queues again behind the others.
 *
 * <p>Settings: {@code usl.handoff.pools} (hikari,dbcp2,agroal), {@code usl.handoff.clients} (64,128),
 * {@code usl.handoff.poolSize} (20), {@code usl.handoff.holdMillis} (10), {@code usl.handoff.timeoutMillis} (1000),
 * {@code usl.handoff.seconds} (10), {@code usl.handoff.warmupSeconds} (2), {@code usl.reps} (10). Output:
 * {@code metrics/Handoff/handoff.csv}, one row per run, in an order shuffled per repetition.
 *
 * @author Vlad Mihalcea
 */
public class HandoffExperimentTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(HandoffExperimentTest.class);

    private static final List<String> POOLS = list("usl.handoff.pools", "hikari,dbcp2,agroal");
    private static final List<String> CLIENTS = list("usl.handoff.clients", "64,128");
    private static final int POOL_SIZE = Integer.getInteger("usl.handoff.poolSize", 20);
    private static final int HOLD_MILLIS = Integer.getInteger("usl.handoff.holdMillis", 10);
    private static final int TIMEOUT_MILLIS = Integer.getInteger("usl.handoff.timeoutMillis", 1_000);
    private static final long SECONDS = Long.getLong("usl.handoff.seconds", 10);
    private static final long WARMUP_SECONDS = Long.getLong("usl.handoff.warmupSeconds", 2);
    private static final int REPS = Integer.getInteger("usl.reps", 10);

    private static List<String> list(String property, String defaults) {
        return Arrays.stream(System.getProperty(property, defaults).split(",")).map(String::trim).toList();
    }

    private record Cell(String pool, int clients, int gateThreadsPerClient) {
    }

    @Test
    public void clientsStarveWithoutAFairGate() throws Exception {
        List<Cell> cells = new ArrayList<>();
        for (String pool : POOLS) {
            for (String clients : CLIENTS) {
                for (int threads = 0; threads <= ClosedLoopClients.GATE_THREADS_PER_CLIENT; threads++) {
                    cells.add(new Cell(pool, Integer.parseInt(clients), threads));
                }
            }
        }
        try (CsvWriter csv = new CsvWriter(CsvWriter.metricsPath("Handoff", "handoff.csv"), "pool", "clients",
                "pool_size", "hold_ms", "timeout_ms", "gate_threads_per_client", "rep", "tps", "fifo_wait_ms",
                "failures", "failed_client_share", "threads", "thread_committed_min", "thread_committed_max",
                "fairness")) {
            for (int rep = 0; rep < REPS; rep++) {
                Collections.shuffle(cells, new Random(1_000L + rep));
                for (Cell cell : cells) {
                    ClosedLoopClients clients = new ClosedLoopClients((connection, random) -> hold(), List.of(
                            new LiveConcurrencyRun.Phase(cell.clients(), WARMUP_SECONDS * 1_000),
                            new LiveConcurrencyRun.Phase(cell.clients(), SECONDS * 1_000)),
                            cell.gateThreadsPerClient(), rep, nanos -> { });
                    DataSource pool = pool(cell.pool());
                    double seconds;
                    try {
                        seconds = clients.run(pool)[1];
                    } finally {
                        ((AutoCloseable) pool).close();
                    }
                    ClosedLoopClients.PhaseLog log = clients.logs().get(1);
                    double tps = log.committed() / seconds;
                    double fifoWaitMillis = 1e3 * (cell.clients() - POOL_SIZE) / tps;
                    double failedShare = log.failedClientSeconds()
                            / (log.failedClientSeconds() + log.committedClientSeconds());
                    long[] perThread = log.committedPerThread();
                    csv.writeRow(cell.pool(), cell.clients(), POOL_SIZE, HOLD_MILLIS, TIMEOUT_MILLIS,
                            cell.gateThreadsPerClient(), rep, tps, fifoWaitMillis, log.failures(), failedShare,
                            log.threads(), perThread[0], perThread[perThread.length - 1], log.fairness());
                    LOGGER.info("{} rep {}: {} tx/s, first-come wait {} ms, {} failures, {}% of the client time in them, "
                                    + "fairness {}", cell, rep, Math.round(tps), Math.round(fifoWaitMillis),
                            log.failures(), String.format("%.1f", 100 * failedShare),
                            String.format("%.2f", log.fairness()));
                    assertTrue(log.committed() > 0, cell + " committed nothing");
                    assertTrue(fifoWaitMillis < TIMEOUT_MILLIS / 2.0,
                            cell + ": the timeout is too short for the load, " + fifoWaitMillis + " ms");
                }
            }
        }
    }

    private static void hold() throws SQLException {
        try {
            Thread.sleep(HOLD_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException(e);
        }
    }

    /** The pool with its connections open. */
    private static DataSource pool(String id) throws Exception {
        DataSource pool = switch (id) {
            case "hikari" -> {
                HikariConfig config = new HikariConfig();
                config.setDataSource(new StubDataSource());
                config.setMaximumPoolSize(POOL_SIZE);
                config.setConnectionTimeout(TIMEOUT_MILLIS);
                yield new HikariDataSource(config);
            }
            case "dbcp2" -> {
                BasicDataSource dataSource = new BasicDataSource();
                dataSource.setDriver(new StubDriver());
                dataSource.setUrl(StubDriver.URL);
                dataSource.setMaxTotal(POOL_SIZE);
                dataSource.setMaxIdle(POOL_SIZE);
                dataSource.setMaxWaitMillis(TIMEOUT_MILLIS);
                yield dataSource;
            }
            case "agroal" -> AgroalDataSource.from(new AgroalDataSourceConfigurationSupplier()
                    .connectionPoolConfiguration(cp -> cp.maxSize(POOL_SIZE).minSize(POOL_SIZE).initialSize(POOL_SIZE)
                            .acquisitionTimeout(Duration.ofMillis(TIMEOUT_MILLIS))
                            .connectionFactoryConfiguration(cf -> cf.connectionProviderClass(StubDriver.class)
                                    .jdbcUrl(StubDriver.URL))));
            default -> throw new IllegalArgumentException("Unknown pool: " + id);
        };
        List<Connection> open = new ArrayList<>();
        for (int i = 0; i < POOL_SIZE; i++) {
            open.add(pool.getConnection());
        }
        for (Connection connection : open) {
            connection.close();
        }
        return pool;
    }

    /** The stub connections behind a JDBC driver, for the pools that take one. */
    public static final class StubDriver implements Driver {

        static final String URL = "stub:handoff";

        @Override
        public Connection connect(String url, Properties info) {
            return new StubDataSource().getConnection();
        }

        @Override
        public boolean acceptsURL(String url) {
            return url.startsWith("stub:");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }
    }
}
