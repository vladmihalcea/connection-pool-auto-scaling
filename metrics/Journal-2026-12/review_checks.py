"""The numbers of the journal draft that aggregate.py does not print, added with the review of 24 Dec 2026. Reads the
same Hostner files (and H6/search-replay-runs.csv) and writes no data file:

  1  H1a without its allowance, and H4 by relative width
  2  what a fit over a few pool sizes delivers, against interpolation, a parabola, and Amdahl's law
  3  the client time that the live runs lose in failed acquisitions, and the tail against static-96
  4  H2 paired by repetition, with intervals
  5  what the controllers estimated: usl-optimum's N*, usl-plateau's target, and how often the searches moved
  6  the JMH load profile, whose gate orders the clients below 128 and not at 128
  7  the shared database: throughput per instance, total against connections, the client's CPU
  8  H6 rescored with a limit on the size
  9  the third USL parameter: the fitted lambda against the measured X(1), and the sizes when lambda is fixed to it

    python -I review_checks.py > review-checks.txt
"""
import csv
import glob
import io
import math
import os
import statistics as st
import sys
import zipfile
from collections import defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from aggregate import SWEEPS, block, f, family, n_eta, nstar, read, t95, usl  # noqa: E402

CELLS = [('postgresql', 'tpcc'), ('postgresql', 'oltpReadWrite'), ('mysql', 'tpcc'), ('mysql', 'oltpReadWrite')]
ORDER = ['static-96', 'static-10', 'usl-optimum', 'usl-plateau', 'usl-response-time', 'usl-response-time@eps:0.01',
         'pid', 'hill-climb', 'genetic', 'reactive']


def title(text):
    print('\n=== ' + text)


def live_file(db, wl, kind):
    return os.path.join(block('live-pg' if db == 'postgresql' else 'live-mysql'), 'metrics', 'ConcurrencyAdaptation',
                        '%s-hikari-%s-%s.csv' % (db, wl, kind))


def reps_kept(db, wl, r):
    # the last live block stopped after 7 repetitions of this cell, see aggregate.py
    return not (db == 'mysql' and wl == 'oltpReadWrite') or int(r['rep']) <= 6


# ------------------------------------------------------------------------------------------------ sweeps
def load_sweeps():
    curves, starts, fits = defaultdict(dict), {}, {}
    for db, d in SWEEPS.items():
        for r in read(os.path.join(d, 'plateau-curves.csv')):
            curves[(db, family(r['source']), r['pool'], r['workload'])][int(f(r['pool_size']))] = (f(r['tps_mean']),
                                                                                                   f(r['tps_sd']))
        for r in read(os.path.join(d, 'plateau-start.csv')):
            starts[(db, family(r['source']), r['pool'], r['workload'], f(r['eps']))] = r
        for r in read(os.path.join(d, 'plateau-fits.csv')):
            fits[(db, family(r['source']), r['pool'], r['workload'])] = r
    return curves, starts, fits


def strict_h1a(curves, starts, fits):
    title('1. H1a without the allowance delta, and H4 by relative width')
    groups = defaultdict(list)
    for k in curves:
        groups[k[:2]].append(k)
    for g, ks in sorted(groups.items()):
        cells = []
        for eps in (0.01, 0.05, 0.1):
            strict = sum(f(starts[k + (eps,)]['share_of_peak_at_fitted']) >= 1 - eps for k in ks)
            cells.append('eps %g: H1a %d, without delta %d' % (eps, sum(starts[k + (eps,)]['h1a'] == 'true' for k in ks),
                                                               strict))
        print('%-10s %-7s %2d curves | %s' % (g[0], g[1], len(ks), ' | '.join(cells)))
    dense = [k for k in curves if k[0] == 'postgresql' and k[1] == 'dense']
    print('PostgreSQL dense, share of the measured peak at the fitted N_0.05: %.3f to %.3f' % (
        min(f(starts[k + (0.05,)]['share_of_peak_at_fitted']) for k in dense),
        max(f(starts[k + (0.05,)]['share_of_peak_at_fitted']) for k in dense)))
    print('H4 narrower: absolute width %d, relative width %d of %d curves' % (
        sum(r['h4_narrower'] == 'true' for r in fits.values()),
        sum(f(r['n005_relative_width']) < f(r['nstar_relative_width']) for r in fits.values()), len(fits)))


def fit_usl(n, x, fixed=None):
    """Least squares with sigma, kappa >= 0: lambda in closed form, or fixed, and (sigma, kappa) on a refined grid."""
    n, x = np.asarray(n, float), np.asarray(x, float)
    s = np.concatenate([[0], np.logspace(-6, 0, 37)])
    k = np.concatenate([[0], np.logspace(-9, -1, 37)])
    for _ in range(12):
        sg, kp = np.meshgrid(s, k, indexing='ij')
        g = n / (1 + sg[..., None] * (n - 1) + kp[..., None] * n * (n - 1))
        lam = (g * x).sum(-1) / (g * g).sum(-1) if fixed is None else np.full(sg.shape, float(fixed))
        cost = ((lam[..., None] * g - x) ** 2).sum(-1)
        a, b = np.unravel_index(cost.argmin(), cost.shape)
        best = (lam[a, b], s[a], k[b])
        s = np.unique(np.linspace(s[max(a - 1, 0)], s[min(a + 1, len(s) - 1)], 21))
        k = np.unique(np.linspace(k[max(b - 1, 0)], k[min(b + 1, len(k) - 1)], 21))
    return best


def start_of(y, eps):
    """The smallest size (1, 2, ...) whose predicted throughput is within eps of the predicted best up to the cap."""
    return int(np.argmax(y >= (1 - eps) * y.max() * (1 - 1e-12))) + 1


def few_sizes(curves, starts, eps=0.05, draws=40):
    title('2. The plateau start from a few pool sizes (eps 5%%, %d random designs per dense curve)' % draws)
    print('each design: the largest size, one size up to 8, the others at random between; one fork of noise per size;\n'
          'scored on the mean curve of the 10 forks: share of runs with at least 94% of the peak (H1a\'s pass mark), and\n'
          'the median of the chosen size over the measured plateau start')
    sizes = {}

    def predict(model, n, x, cap):
        grid = np.arange(1, cap + 1, dtype=float)
        if model == 'interpolation':
            return np.interp(grid, n, x)
        if model == 'parabola':
            return np.polyval(np.polyfit(n, x, 2), grid)
        if model == 'Amdahl':
            sg = np.linspace(0, 1, 4001)[:, None]
            g = np.asarray(n) / (1 + sg * (np.asarray(n) - 1))
            lam = (g * x).sum(1) / (g * g).sum(1)
            i = ((lam[:, None] * g - x) ** 2).sum(1).argmin()
            return lam[i] * grid / (1 + sg[i, 0] * (grid - 1))
        lam, s, k = fit_usl(n, x)
        return usl(lam, s, k, grid)

    models = ['USL', 'interpolation', 'parabola', 'Amdahl']
    for db in ('postgresql', 'mysql'):
        keys = sorted(k for k in curves if k[0] == db and k[1] != 'fixed')
        for count in (4, 6, 10):
            rng = np.random.default_rng(1)
            share, ratio = defaultdict(list), defaultdict(list)
            for key in keys:
                c = curves[key]
                z = sorted(c)
                peak = max(v for v, _ in c.values())
                measured = f(starts[key + (eps,)]['measured'])
                small = [i for i in z if i <= 8]
                middle = [i for i in z if 8 < i < z[-1]]
                for _ in range(draws):
                    n = sorted({z[-1], int(rng.choice(small))} | set(int(i) for i in rng.choice(middle, count - 2, False)))
                    x = np.array([max(1e-9, c[i][0] + c[i][1] * rng.standard_normal()) for i in n])
                    for m in models:
                        chosen = start_of(predict(m, np.array(n, float), x, z[-1]), eps)
                        share[m].append(np.interp(chosen, z, [c[i][0] for i in z]) / peak)
                        ratio[m].append(chosen / measured)
            sizes[db, count] = keys
            print('%-10s %2d curves, %2d sizes | %s' % (db, len(keys), count, ' | '.join(
                '%s %3.0f%% of runs, size %.2f x start' % (m, 100 * np.mean(np.array(share[m]) >= 0.94),
                                                           np.median(ratio[m])) for m in models)))


# ------------------------------------------------------------------------------------------------ live runs
def live_time():
    title('3. Client time of the live runs, HikariCP: clients in committed transactions = tx/s x mean response time')
    print('lost = the share of the clients that is not in a committed transaction; a failed acquisition waits two 10 s\n'
          'timeouts, so failures x 20 s over the client time of the 120 s phase is the same share computed the other way')
    for db, wl in CELLS:
        d = defaultdict(list)
        for r in read(live_file(db, wl, 'phases')):
            if reps_kept(db, wl, r):
                d[r['policy'], int(r['phase'])].append(r)
        print('\n--- %s %s' % (db, wl))
        for p in ORDER:
            cells = []
            for i in (2, 3):
                rs = d[p, i]
                m = int(rs[0]['clients'])
                mean = lambda c: st.fmean(f(r[c]) for r in rs)
                inside = st.fmean(f(r['tps']) * f(r['response_mean_ms']) / 1e3 for r in rs)
                cells.append('%3d cl: %5.1f in tx, lost %4.1f%% (failures x 20 s %4.1f%%), fail %5.1f, p99 %6.1f, '
                             'p99.9 %7.1f ms' % (m, inside, 100 * (1 - inside / m),
                                                 100 * mean('failures') * 20 / (m * mean('seconds')), mean('failures'),
                                                 mean('response_p99_ms'), mean('response_p999_ms')))
            print('%-27s %s' % (p, ' | '.join(cells)))


def paired_h2(fits):
    title('4. H2, paired by repetition: throughput of the second half of the phase over the baseline\'s, 95% t interval')
    for db, wl in CELLS:
        fit = fits[(db, 'dense', 'hikari', wl)]
        lam, sg, kp = f(fit['lambda']), f(fit['sigma']), f(fit['kappa'])
        predicted = usl(lam, sg, kp, n_eta(sg, kp)) / usl(lam, sg, kp, nstar(sg, kp))
        d = {(r['policy'], int(r['rep']), int(r['phase'])): f(r['steady_tps'])
             for r in read(live_file(db, wl, 'phases')) if reps_kept(db, wl, r)}
        reps = sorted({k[1] for k in d})
        print('\n--- %s %s, %d repetitions, pass mark %.3f' % (db, wl, len(reps), predicted - 0.01))
        for base in ('usl-optimum', 'static-96'):
            for p in ('usl-plateau', 'usl-response-time', 'usl-response-time@eps:0.01'):
                cells = []
                for i, m in ((2, 128), (3, 64)):
                    x = [d[p, r, i] / d[base, r, i] for r in reps]
                    c = t95(len(x)) * st.stdev(x) / math.sqrt(len(x))
                    cells.append('%d cl %.3f [%.3f, %.3f]' % (m, st.fmean(x), st.fmean(x) - c, st.fmean(x) + c))
                print('  over %-12s %-27s %s' % (base, p, ' | '.join(cells)))


def estimates(fits):
    title('5. What the controllers estimated at the end of the 128-client phase, and how often the searches moved')
    for db, wl in CELLS:
        last, sizes = {}, defaultdict(set)
        for r in read(live_file(db, wl, 'windows')):
            if reps_kept(db, wl, r):
                k = (r['policy'], int(r['rep']), int(r['phase']))
                last[k] = r
                sizes[k].add(int(r['pool_size']))
        fit = fits[(db, 'dense', 'hikari', wl)]
        sg, kp = f(fit['sigma']), f(fit['kappa'])
        ints = lambda p, c: sorted(int(r[c]) for (q, _, i), r in last.items() if q == p and i == 2)
        print('\n--- %s %s: sweep N* %.0f, N_eta %.0f' % (db, wl, nstar(sg, kp), n_eta(sg, kp)))
        print('  usl-optimum N* estimate (-1: no accepted fit) %s, pool %s' % (ints('usl-optimum', 'optimum_estimate'),
                                                                              ints('usl-optimum', 'pool_size')))
        print('  usl-plateau target estimate                   %s' % ints('usl-plateau', 'plateau_estimate'))
        for p in ('hill-climb', 'genetic'):
            print('  %-10s distinct sizes per phase, median of the repetitions %s, pool at the end of the 8-client '
                  'phase %s, of the 128-client phase %s' % (p, [st.median(len(v) for (q, _, i), v in sizes.items()
                                                                         if q == p and i == j) for j in range(5)],
                                                            sorted(int(r['pool_size']) for (q, _, i), r in last.items()
                                                                   if q == p and i == 0), ints(p, 'pool_size')))


def gate():
    title('6. The JMH load profile, 128 threads behind a gate of M permits: ordered at M = 64, not at M = 128')
    print('increasing load; failed acquisitions per 5 s iteration, clients in committed transactions, p99')
    for db, name in (('postgresql', 'profiles-pg'), ('mysql', 'profiles-mysql')):
        d = defaultdict(list)
        for r in read(glob.glob(os.path.join(block(name), 'metrics/jmh-results/LoadProfileBenchmark-*-iterations.csv'))[0]):
            d[r['workload'], r['profile'], r['policy'], int(r['clients'])].append(r)
        for wl in ('tpcc', 'oltpReadWrite'):
            for p in ('static-96', 'static-10', 'usl-optimum', 'usl-plateau'):
                cells = []
                for prof, m in (('steady', 64), ('increasing', 64), ('increasing', 128)):
                    rs = d[wl, prof, p, m]
                    mean = lambda c: st.fmean(f(r[c]) for r in rs)
                    inside = st.fmean(f(r['tps']) * f(r['response_mean_ms']) / 1e3 for r in rs)
                    wait = 1e3 * max(0.0, m - mean('pool_mean')) / mean('tps')
                    cells.append('%s M=%d: fail %5.1f, in tx %5.1f, pool %4.1f, p99 %5.0f, first-come wait %3.0f ms' % (
                        prof, m, mean('failures'), inside, mean('pool_mean'), mean('response_p99_ms'), wait))
                print('%-10s %-13s %-12s %s' % (db, wl, p, ' | '.join(cells)))


# ------------------------------------------------------------------------------------------------ shared database
def shared():
    title('7. Shared database: total tx/s, open connections, tx/s of the slowest and the fastest instance')
    for db, name in (('postgresql', 'shared-pg'), ('mysql', 'shared-mysql')):
        for wl in ('readMostly', 'oltpReadWrite'):
            d = defaultdict(list)
            for r in read(os.path.join(block(name), 'metrics', 'SharedDatabase', '%s-%s-phases.csv' % (db, wl))):
                d[r['policy'], int(r['instances'])].append(r)
            print('\n--- %s %s' % (db, wl))
            for p in ('static-10', 'static-neta', 'static-nstar', 'usl-optimum', 'usl-response-time'):
                cells = []
                for i in range(1, 7):
                    m = lambda c: st.fmean(f(r[c]) for r in d[p, i])
                    cells.append('%6.0f %3.0f %5.0f-%-5.0f' % (m('throughput'), m('open_connections'),
                                                              m('instance_throughput_min'), m('instance_throughput_max')))
                print('%-12s %s' % (d[p, 1][0]['resolved'], ' | '.join(cells)))
    archive = glob.glob(os.path.join(block('shared-pg'), 'pidstat.log.zip'))[0]
    samples = []
    with zipfile.ZipFile(archive) as z:
        for line in io.TextIOWrapper(z.open(z.namelist()[0]), 'utf-8', errors='replace'):
            s = line.split()
            if 'java' in line and len(s) > 8:
                try:
                    samples.append(float(s[7]) / 12)
                except ValueError:
                    pass
    samples.sort()
    print('\nclient CPU of the PostgreSQL block, %% of 12 threads: median %.0f, p90 %.0f, max %.0f (%d samples)' % (
        samples[len(samples) // 2], samples[int(0.9 * len(samples))], samples[-1], len(samples)))


# ------------------------------------------------------------------------------------------------ H6
def h6():
    title('8. H6 rescored: at least 94% of the best throughput with at most k times the measured 5% plateau start')
    runs = defaultdict(list)
    for r in read(os.path.join(HERE, 'H6', 'search-replay-runs.csv')):
        runs[(r['source'], r['pool'], r['workload']), r['policy']].append(r)
    keys = sorted({k for k, _ in runs})
    policies = ['usl-plateau', 'usl-response-time', 'usl-optimum', 'genetic', 'hill-climb', 'static-cap']
    never = math.inf
    med = lambda c, p, col: st.median(never if f(r[col]) < 0 else f(r[col]) for r in runs[c, p])
    print('hypothesized metric, windows within 5%% of the best throughput: a pool fixed at the largest size reaches it in '
          'the first window on %d of %d curves' % (sum(med(c, 'static-cap', 'windows_to_5pct') == 0 for c in keys), len(keys)))
    print('  a window is not a size: the genetic search spends two windows per size')
    for k in ('1.25', '1.5', '2.0'):
        print('k = ' + k)
        s = {(c, p): med(c, p, 'settled_sizes_' + k) for c in keys for p in policies}
        for p in policies:
            v = [s[c, p] for c in keys]
            ok = [x for x in v if x < never]
            print('  %-18s settles on %2d of %d curves, after a median of %s distinct sizes [%s, %s]' % (
                p, len(ok), len(keys), *(('%g' % x) for x in ((st.median(ok), min(ok), max(ok)) if ok else (never,) * 3))))
        for p in ('usl-plateau', 'usl-response-time'):
            print('  %s needs fewer than both searches on %d curves, fewer than genetic on %d' % (
                p, sum(s[c, p] < min(s[c, 'genetic'], s[c, 'hill-climb']) for c in keys),
                sum(s[c, p] < s[c, 'genetic'] for c in keys)))
    print('medians over the curves: final size over the measured 5% start, final share of the best, distinct sizes in 200 windows')
    for p in policies:
        print('  %-18s %.2f  %.3f  %.1f' % (p, st.median(med(c, p, 'final_size') / f(runs[c, p][0]['start_5pct']) for c in keys),
                                            st.median(med(c, p, 'final_share') for c in keys),
                                            st.median(med(c, p, 'distinct_sizes') for c in keys)))
    print('  fitted N_eta over the measured 5%% start: median %.2f' % st.median(
        f(runs[c, 'genetic'][0]['fitted_target']) / f(runs[c, 'genetic'][0]['start_5pct']) for c in keys))
    out = [c for c in keys if s[c, 'usl-plateau'] == never]
    print('  curves on which usl-plateau does not settle at k = 2: %s' % ', '.join('/'.join(c) for c in out))


# ------------------------------------------------------------------------------------------------ third parameter
def third_parameter(curves, starts, fits, eps=0.05):
    title('9. The third parameter: fitted lambda over the measured X(1), and the sizes when lambda is fixed to X(1)')
    print('N^ and N_0.05: free lambda -> lambda = X(1); share: throughput at the fitted N_0.05 (next swept size) over the\n'
          'measured peak; X(4)/4 over X(1): the measured slope near the origin')
    ratio, size, peak, passed = [], [], [], defaultdict(lambda: [0, 0, 0])
    for key in sorted(k for k in fits if 1 in curves[k]):
        c = curves[key]
        z = sorted(c)
        x = np.array([c[i][0] for i in z])
        lam, s, k = (f(fits[key][p]) for p in ('lambda', 'sigma', 'kappa'))
        _, s1, k1 = fit_usl(z, x, x[0])
        grid = np.arange(1, z[-1] + 1, dtype=float)
        a, b = start_of(usl(lam, s, k, grid), eps), start_of(usl(x[0], s1, k1, grid), eps)
        top = lambda s, k: math.sqrt((1 - s) / k) if k > 1e-9 else math.inf
        share = lambda n: c[min(i for i in z if i >= n)][0] / x.max()
        ratio.append(lam / x[0])
        size.append((abs(a - b), abs(a - b) / a))
        if top(s, k) < math.inf and top(s1, k1) < math.inf:
            peak.append((abs(top(s, k) - top(s1, k1)), abs(1 - top(s1, k1) / top(s, k))))
        p = passed[key[0]]
        p[0] += 1
        p[1] += share(a) >= 0.94
        p[2] += share(b) >= 0.94
        print('%-10s %-7s %-6s %-13s lambda %7.1f, X(1) %7.1f, ratio %.2f | X(4)/4 %.2f | N^ %5.1f -> %5.1f | '
              'N_0.05 %2d -> %2d | share %.3f -> %.3f' % (*key, lam, x[0], lam / x[0], c[4][0] / 4 / x[0], top(s, k),
                                                          top(s1, k1), a, b, share(a), share(b)))
    print('%d curves: lambda / X(1) from %.2f to %.2f, median %.2f, within 10%% on %d' % (
        len(ratio), min(ratio), max(ratio), st.median(ratio), sum(abs(r - 1) <= 0.1 for r in ratio)))
    both = lambda v: 'at most %.1f (median %.1f), relative %.1f%% (%.1f%%)' % (
        max(a for a, _ in v), st.median(a for a, _ in v), 100 * max(b for _, b in v), 100 * st.median(b for _, b in v))
    print('lambda fixed to X(1): N_0.05 moves by %s\n                      N^ moves by %s, %d curves with a peak in both '
          'fits' % (both(size), both(peak), len(peak)))
    for db, (n, free, held) in sorted(passed.items()):
        print('%s: at least 94%% of the measured peak on %d of %d curves with lambda free, on %d with lambda = X(1)' % (
            db, free, n, held))


if __name__ == '__main__':
    sweeps, plateau, fitted = load_sweeps()
    strict_h1a(sweeps, plateau, fitted)
    few_sizes(sweeps, plateau)
    live_time()
    paired_h2(fitted)
    estimates(fitted)
    gate()
    shared()
    h6()
    third_parameter(sweeps, plateau, fitted)
