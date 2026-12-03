package com.vladmihalcea.phd.pool.controller;

import com.vladmihalcea.phd.pool.usl.SizingTarget;

import java.util.Arrays;
import java.util.List;

/**
 * Creates the sizing policies by id, so the simulated and the live experiments compare the same set under the
 * same names:
 * <ul>
 *   <li>{@code static-<n>}: a fixed pool of {@code n} connections ({@code static-10} is HikariCP's default);</li>
 *   <li>{@code reactive}: growth by one connection per window with a slow p99 acquisition
 *       ({@link ReactiveTimeoutPolicy});</li>
 *   <li>{@code flexypool-increment}: FlexyPool's own grow-on-timeout strategy, live runs only
 *       ({@link FlexyPoolIncrementPolicy});</li>
 *   <li>{@code pid}: the control-theoretic baseline ({@link PidPoolSizePolicy});</li>
 *   <li>{@code hill-climb}: the model-free throughput climb ({@link ThroughputProbePolicy});</li>
 *   <li>{@code genetic}: the search-based baseline ({@link GeneticPoolSizePolicy});</li>
 *   <li>{@code usl-optimum}: the ICASC controller, which targets {@code N*} ({@link UslAutoScalingController});</li>
 *   <li>{@code usl-plateau}: the target below {@code N*} from a throughput fit ({@link UslPlateauController});</li>
 *   <li>{@code usl-response-time}: the elastic controller that follows the demand and characterizes steady loads
 *       with a lease-time fit ({@link UslResponseTimeController}).</li>
 * </ul>
 * The plateau-seeking policies and the genetic search take a {@link SizingTarget} (by default the point of
 * diminishing returns, {@code eta:0.1}); an id can carry its own, {@code usl-response-time@eps:0.01}, so one
 * experiment can compare both targets, and {@code usl-plateau@nstar} is the same controller aimed at {@code N*}. The
 * suffix {@code @drift:rescale} makes {@code usl-plateau} and {@code usl-response-time} rescale their history on a drift
 * instead of flushing it ({@link #DRIFT_RESCALE}). The suffix {@code @restart:load} makes {@code hill-climb} and
 * {@code genetic} search again when the offered load changes ({@link #RESTART_ON_LOAD}).
 *
 * @author Vlad Mihalcea
 */
public final class Policies {

    /** Every adaptive policy, in the order the experiments report them. */
    public static final List<String> ADAPTIVE = List.of("reactive", "pid", "hill-climb", "genetic", "usl-optimum",
            "usl-plateau", "usl-response-time");

    private Policies() {
    }

    /**
     * @param id                   the policy id (see the class comment), optionally with its own target after
     *                             {@code @}, for example {@code usl-response-time@eps:0.01}, and the suffixes
     *                             {@link #DRIFT_RESCALE} and {@link #RESTART_ON_LOAD}
     * @param minSize              the smallest pool size
     * @param maxSize              the largest pool size
     * @param target               where below {@code N*} the plateau-seeking policies and the genetic search size
     *                             the pool, unless the id names its own
     * @param seed                 the seed of the randomized policies
     * @param reactiveTimeoutNanos the p99 acquisition time above which the reactive policy grows the pool, and the
     *                             acquisition time above which FlexyPool's strategy does
     */
    public static ScalingPolicy create(String id, int minSize, int maxSize, SizingTarget target, long seed,
                                       long reactiveTimeoutNanos) {
        String[] parts = id.split("@");
        String base = parts[0];
        SizingTarget own = target;
        boolean rescaleOnDrift = false;
        boolean restartOnLoad = false;
        for (int i = 1; i < parts.length; i++) {
            if (DRIFT_RESCALE.equals(parts[i])) {
                rescaleOnDrift = true;
            } else if (RESTART_ON_LOAD.equals(parts[i])) {
                restartOnLoad = true;
            } else {
                own = SizingTarget.parse(parts[i]);
            }
        }
        ScalingPolicy policy = createBase(base, minSize, maxSize, own, seed, reactiveTimeoutNanos);
        if (rescaleOnDrift) {
            if (policy instanceof UslPlateauController plateau) {
                plateau.rescaleOnDrift();
            } else if (policy instanceof UslResponseTimeController responseTime) {
                responseTime.rescaleOnDrift();
            } else {
                throw new IllegalArgumentException(DRIFT_RESCALE + " applies to usl-plateau and usl-response-time: "
                        + id);
            }
        }
        if (restartOnLoad) {
            if (!(policy instanceof SearchPolicy search)) {
                throw new IllegalArgumentException(RESTART_ON_LOAD + " applies to hill-climb and genetic: " + id);
            }
            policy = new RestartOnLoadChange(search);
        }
        return parts.length == 1 ? policy : new Named(id, policy);
    }

    /**
     * The id suffix that makes the plateau-seeking USL controllers rescale their history on a drift instead of
     * flushing it ({@link UslPlateauController#rescaleOnDrift()}), for example {@code usl-plateau@drift:rescale}; it
     * combines with a target, {@code usl-response-time@eps:0.01@drift:rescale}.
     */
    public static final String DRIFT_RESCALE = "drift:rescale";

    /**
     * The id suffix that makes the search policies start a new search when the offered load changes
     * ({@link RestartOnLoadChange}), for example {@code genetic@restart:load}. Without it they are the policies of the
     * Hostner campaign, which restart only on a change of the throughput.
     */
    public static final String RESTART_ON_LOAD = "restart:load";

    private static ScalingPolicy createBase(String id, int minSize, int maxSize, SizingTarget target, long seed,
                                            long reactiveTimeoutNanos) {
        if (id.startsWith("static-")) {
            return new StaticPolicy(id, Integer.parseInt(id.substring("static-".length())));
        }
        return switch (id) {
            case "reactive" -> new ReactiveTimeoutPolicy(minSize, maxSize, reactiveTimeoutNanos);
            case FlexyPoolIncrementPolicy.ID -> new FlexyPoolIncrementPolicy(maxSize, reactiveTimeoutNanos);
            case "pid" -> new PidPoolSizePolicy(PidPoolSizePolicy.Config.defaults(minSize, maxSize));
            case "hill-climb" -> new ThroughputProbePolicy(ThroughputProbePolicy.Config.defaults(minSize, maxSize));
            case "genetic" -> new GeneticPoolSizePolicy(
                    GeneticPoolSizePolicy.Config.defaults(minSize, maxSize, target, seed));
            case "usl-optimum" -> new UslAutoScalingController(minSize, maxSize);
            case "usl-plateau" -> new UslPlateauController(
                    UslPlateauController.Config.defaults(minSize, maxSize).withTarget(target));
            case "usl-response-time" -> new UslResponseTimeController(
                    UslResponseTimeController.Config.defaults(minSize, maxSize, target));
            default -> throw new IllegalArgumentException("Unknown policy: " + id + " (known: static-<n>, "
                    + String.join(", ", ADAPTIVE) + ", " + FlexyPoolIncrementPolicy.ID + ")");
        };
    }

    /** The policy under its full id (with the target suffix), so the CSV series stay apart. */
    public record Named(String id, ScalingPolicy delegate) implements ScalingPolicy {
        @Override
        public int decide(WindowSample sample) {
            return delegate.decide(sample);
        }

        @Override
        public void reset() {
            delegate.reset();
        }

        @Override
        public String state() {
            return delegate.state();
        }
    }

    /** The size a policy's pool starts at: its own size for a static policy, else {@code minSize}. */
    public static int initialSize(String id, int minSize) {
        return id.startsWith("static-") ? Integer.parseInt(id.substring("static-".length()).split("@")[0]) : minSize;
    }

    /** The policy itself, unwrapped from its {@link Named} id and from {@link RestartOnLoadChange}. */
    public static ScalingPolicy unwrap(ScalingPolicy policy) {
        ScalingPolicy inner = policy instanceof Named named ? named.delegate() : policy;
        return inner instanceof RestartOnLoadChange restarting ? restarting.search() : inner;
    }

    /** Splits a comma-separated list of policy ids. */
    public static List<String> parse(String spec) {
        return Arrays.stream(spec.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
