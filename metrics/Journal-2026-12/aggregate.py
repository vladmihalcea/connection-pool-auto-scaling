"""Aggregates the Hostner campaign (21 Nov - 3 Dec 2026) into chart-ready files and prints the numbers of the
journal draft. Reads only the final blocks of metrics/Hostner-2026-11 (s66 = database, s68 = client):

  RQ1  K1 sweeps, scored by PlateauStartReportTest: analysis-phase-a (PostgreSQL), analysis-phase-c-sweeps (MySQL)
  RQ2  L3 live runs (ConcurrencyAdaptationExperimentTest): live-pg, live-mysql, live-pools-pg, live-pools-mysql
       live-mysql oltpReadWrite: reps 0-6 only (s66 throttled to 100 Mbps at 06:30 UTC on 3 Dec, see the
       NOTE-bandwidth-throttle.txt of that folder); its summary CSV is recomputed here from the phases CSV
  RQ3  shared-pg, shared-mysql (SharedDatabaseExperimentTest)
  RQ4  drift-pg, drift-mysql (second, complete drift-mysql folder of 29 Nov 07:26 UTC)
  H5   open-pg, open-mysql (OpenArrivalExperimentTest)
  L4   profiles-pg, profiles-mysql (LoadProfileBenchmark); overhead (OverheadBenchmark); sim

    python -I aggregate.py
"""
import csv
import glob
import math
import os
import statistics as st
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
H = os.path.join(HERE, '..', 'Hostner-2026-11')
RES = os.path.join(H, 's68', 'results')

# Student t quantiles (two-sided 95%) by degrees of freedom
T95 = {1: 12.706, 2: 4.303, 3: 3.182, 4: 2.776, 5: 2.571, 6: 2.447, 7: 2.365, 8: 2.306, 9: 2.262, 10: 2.228,
       11: 2.201, 12: 2.179, 13: 2.160, 14: 2.145, 15: 2.131, 19: 2.093, 29: 2.045}


def t95(n):
    df = n - 1
    if df <= 0:
        return float('nan')
    return T95.get(df, T95[max(k for k in T95 if k <= df)])


def mean_ci(values):
    n = len(values)
    m = st.fmean(values)
    if n < 2:
        return m, float('nan')
    return m, t95(n) * st.stdev(values) / math.sqrt(n)


def read(path):
    with open(path, newline='', encoding='utf-8') as f:
        return list(csv.DictReader(f))


def block(name):
    """The newest results folder of a block."""
    folders = sorted(glob.glob(os.path.join(RES, name + '-s68-*')))
    if not folders:
        raise SystemExit('no folder for block ' + name)
    return folders[-1]


def out(*parts):
    path = os.path.join(HERE, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    return path


def write_rows(path, header, rows):
    with open(path, 'w', newline='', encoding='utf-8') as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)


def write_dat(path, header, rows):
    with open(path, 'w', encoding='utf-8') as f:
        f.write('# ' + ' '.join(header) + '\n')
        for r in rows:
            f.write(' '.join(fmt(v) for v in r) + '\n')


def fmt(v):
    if isinstance(v, float):
        return 'NaN' if math.isnan(v) else '%.6g' % v
    return str(v)


def f(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return float('nan')


def usl(lam, sigma, kappa, n):
    return lam * n / (1 + sigma * (n - 1) + kappa * n * (n - 1))


def nstar(sigma, kappa):
    return math.sqrt((1 - sigma) / kappa) if kappa > 0 else float('inf')


def n_eta(sigma, kappa, eta=0.1):
    # kappa (1 + eta) N^2 + eta (sigma - kappa) N - (1 - eta)(1 - sigma) = 0, positive root
    a, b, c = kappa * (1 + eta), eta * (sigma - kappa), -(1 - eta) * (1 - sigma)
    if a == 0:
        return -c / b
    return (-b + math.sqrt(b * b - 4 * a * c)) / (2 * a)


SWEEPS = {'postgresql': os.path.join(H, 'analysis-phase-a', 'metrics', 'PlateauStart'),
          'mysql': os.path.join(H, 'analysis-phase-c-sweeps', 'metrics', 'PlateauStart')}


def family(source):
    if 'fixed128' in source:
        return 'fixed'
    if 'default-config' in source:
        return 'default'
    return 'dense'


# ------------------------------------------------------------------------------------------------ RQ1
def rq1():
    print('\n=== RQ1: plateau start from the K1 sweeps (10 forks)')
    fits = {}
    fit_rows = []
    for db, d in SWEEPS.items():
        for r in read(os.path.join(d, 'plateau-fits.csv')):
            key = (db, family(r['source']), r['pool'], r['workload'])
            fits[key] = r
            lam, sg, kp = f(r['lambda']), f(r['sigma']), f(r['kappa'])
            fit_rows.append([db, key[1], r['pool'], r['workload'], r['max_size'], lam, sg, kp, f(r['r2']),
                             f(r['nhat_lm']), f(r['nstar_measured']), f(r['gamma']), f(r['n_eta_lm']),
                             f(r['nstar_ci95_width']), f(r['n005_ci95_width']), r['h4_narrower']])
    write_rows(out('RQ1', 'fits.csv'),
               ['database', 'family', 'pool', 'workload', 'max_size', 'lambda', 'sigma', 'kappa', 'r2', 'nhat_lm',
                'nstar_measured', 's', 'n_eta_lm', 'nstar_ci95_width', 'n005_ci95_width', 'h4_narrower'], fit_rows)
    print('%-10s %-7s %-6s %-13s %6s %6s %6s %6s %6s %5s' % ('db', 'family', 'pool', 'workload', 'r2', 'Nhat',
                                                            'Nmeas', 's', 'Neta', 'H4'))
    for r in fit_rows:
        print('%-10s %-7s %-6s %-13s %6.4f %6.1f %6.0f %6.2f %6.0f %5s' % (r[0], r[1], r[2], r[3], r[8], r[9], r[10],
                                                                         r[11], r[12], r[15]))

    # H1a, H1b, ratio bound per database, family, and tolerance
    summary = []
    ratio_pts = []
    errors = defaultdict(list)
    for db, d in SWEEPS.items():
        rows = read(os.path.join(d, 'plateau-start.csv'))
        groups = defaultdict(list)
        for r in rows:
            fam = family(r['source'])
            groups[(db, fam, r['eps'])].append(r)
            if fam == 'dense':
                errors[(db, r['eps'])].append(f(r['fitted_minus_measured']))
            mo = f(r['measured_over_fitted_optimum'])
            if fam in ('dense', 'default') and not math.isnan(mo):
                fit = fits[(db, fam, r['pool'], r['workload'])]
                ratio_pts.append([db, fam, r['pool'], r['workload'], f(r['eps']), f(fit['gamma']), mo,
                                  f(r['closed_form_ratio']), f(r['ratio_bound']), r['within_ratio_bound']])
        for (db_, fam, eps), rs in sorted(groups.items()):
            n = len(rs)
            cnt = lambda col: sum(1 for r in rs if r[col] == 'true')
            ratio_n = sum(1 for r in rs if r['within_ratio_bound'] in ('true', 'false'))
            summary.append([db_, fam, eps, n, cnt('h1a'), cnt('h1a_at_fitted_high'), cnt('h1b'), cnt('h1_within_3'),
                            cnt('within_ratio_bound'), ratio_n,
                            min(f(r['share_of_peak_at_fitted']) for r in rs)])
    write_rows(out('RQ1', 'h1-summary.csv'),
               ['database', 'family', 'eps', 'curves', 'h1a', 'h1a_at_fitted_high', 'h1b', 'h1_within_3',
                'within_ratio_bound', 'ratio_defined', 'min_share_of_peak_at_fitted'], summary)
    print('\n%-10s %-7s %-5s %3s %4s %5s %4s %4s %9s %8s' % ('db', 'family', 'eps', 'n', 'H1a', 'H1a+', 'H1b',
                                                          '+-3', 'ratio<bnd', 'minshare'))
    for r in summary:
        print('%-10s %-7s %-5s %3d %4d %5d %4d %4d %4d/%-4d %8.3f' % (r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7],
                                                                     r[8], r[9], r[10]))
    print('\nsigned size error, fitted - measured (dense curves): median [min, max]')
    for (db, eps), v in sorted(errors.items()):
        v = [x for x in v if not math.isnan(x)]
        print('  %-10s eps %-5s %+5.1f [%+.0f, %+.0f]' % (db, eps, st.median(v), min(v), max(v)))
    write_dat(out('RQ1', 'ratio-vs-s.dat'),
              ['database', 'family', 'pool', 'workload', 'eps', 's', 'measured_over_fitted_nstar', 'closed_form',
               'bound', 'within'], ratio_pts)

    # normalized curves for the figure: HikariCP on every workload of both databases
    for db, d in SWEEPS.items():
        curves = defaultdict(list)
        for r in read(os.path.join(d, 'plateau-curves.csv')):
            if family(r['source']) != 'dense' or r['pool'] != 'hikari':
                continue
            curves[r['workload']].append(r)
        for wl, rs in curves.items():
            peak = max(f(r['tps_mean']) for r in rs)
            fit = fits[(db, 'dense', 'hikari', wl)]
            lam, sg, kp = f(fit['lambda']), f(fit['sigma']), f(fit['kappa'])
            rows = [[int(f(r['pool_size'])), f(r['tps_mean']) / peak, f(r['tps_sd']) / peak, f(r['tps_lm']) / peak]
                    for r in rs]
            write_dat(out('RQ1', 'curve-%s-%s.dat' % (db, wl)), ['N', 'x_over_peak', 'sd_over_peak',
                                                              'fit_over_peak'], sorted(rows))
            ns, ne = nstar(sg, kp), n_eta(sg, kp)
            print('  curve %-10s %-13s peak %8.1f tx/s, fitted N* %5.1f, N_eta %5.1f, X(N_eta)/X* %.4f' % (
                db, wl, peak, ns, ne, usl(lam, sg, kp, ne) / usl(lam, sg, kp, ns)))

    # closed-loop response-time bound (fixed 128 clients)
    print('\nresponse-time bound, 128 clients at every size (throughput ratio X(N*)/X(N_eps) vs 1/(1-eps))')
    for db, d in SWEEPS.items():
        for r in read(os.path.join(d, 'response-time-bound.csv')):
            print('  %-10s %-13s eps %-5s N_eps %3.0f N* %3.0f  X-ratio %.4f bound %.4f %-5s  R-ratio %.4f %-5s'
                  '  p99-ratio %.3f' % (db, r['workload'], r['eps'], f(r['n_eps_size']), f(r['nstar_size']),
                                         f(r['throughput_ratio']), f(r['bound']), r['within_bound'],
                                         f(r['mean_response_ratio']), r['measured_within_bound'],
                                         f(r['p99_ratio'])))
    return fits


# ------------------------------------------------------------------------------------------------ RQ2
PHASE_CLIENTS = [8, 32, 128, 64, 16]


def live_runs(path, max_rep=None):
    """One record per (policy, rep): the phases of that run."""
    runs = defaultdict(dict)
    for r in read(path):
        rep = int(r['rep'])
        if max_rep is not None and rep > max_rep:
            continue
        runs[(r['policy'], rep)][int(r['phase'])] = r
    # keep complete runs only
    return {k: v for k, v in runs.items() if len(v) == len(PHASE_CLIENTS)}


def live(name, path, fits_key, fits, max_rep=None):
    runs = live_runs(path, max_rep)
    policies = sorted({p for p, _ in runs})
    overall = {}
    per_phase = {}
    for p in policies:
        reps = [v for (q, _), v in runs.items() if q == p]
        tot_tps, tot_pool, tot_fail = [], [], []
        committed = 0.0
        for v in reps:
            committed += sum(f(v[i]['committed']) for i in v)
            secs = sum(f(v[i]['seconds']) for i in v)
            tot_tps.append(sum(f(v[i]['committed']) for i in v) / secs)
            tot_pool.append(sum(f(v[i]['connection_seconds']) for i in v) / secs)
            tot_fail.append(sum(f(v[i]['failures']) for i in v))
        overall[p] = (len(reps), mean_ci(tot_tps), mean_ci(tot_pool), st.fmean(tot_fail),
                      1000 * sum(tot_fail) / (committed + sum(tot_fail)))
        for i in range(len(PHASE_CLIENTS)):
            per_phase[(p, i)] = (mean_ci([f(v[i]['steady_tps']) for v in reps]),
                                 mean_ci([f(v[i]['steady_pool']) for v in reps]),
                                 mean_ci([f(v[i]['response_mean_ms']) for v in reps]),
                                 mean_ci([f(v[i]['response_p99_ms']) for v in reps]),
                                 st.fmean([f(v[i]['failures']) for v in reps]))
    ref = overall.get('usl-optimum')
    print('\n--- %s (%s)' % (name, os.path.relpath(path, H)))
    print('%-28s %4s %9s %7s %8s %6s %7s %7s %9s %7s' % ('policy', 'reps', 'tx/s', '+-', 'pool', '+-', 'X/Xopt',
                                                         'N/Nopt', 'failures', 'per1000'))
    rows = []
    for p in policies:
        n, (x, xc), (pl, pc), fl, pk = overall[p]
        rx = x / ref[1][0] if ref else float('nan')
        rn = pl / ref[2][0] if ref else float('nan')
        rows.append([p, n, x, xc, pl, pc, rx, rn, fl, pk])
        print('%-28s %4d %9.1f %7.1f %8.1f %6.1f %7.3f %7.3f %9.1f %7.3f' % (p, n, x, xc, pl, pc, rx, rn, fl, pk))
    write_rows(out('RQ2', 'live-%s-overall.csv' % name),
               ['policy', 'reps', 'tps', 'tps_ci95', 'mean_pool', 'mean_pool_ci95', 'tps_over_usl_optimum',
                'pool_over_usl_optimum', 'failures_per_run', 'failures_per_1000'], rows)
    # throughput against connections, relative to the 96-connection static pool, for the scatter figure
    big = overall.get('static-96')
    if big:
        with open(out('RQ2', 'scatter-%s.dat' % name), 'w', encoding='utf-8') as fh:
            fh.write('# policy mean_pool mean_pool_ci tps_over_static96 tps_ci_over_static96 failures_per_1000\n')
            for p in policies:
                n, (x, xc), (pl, pc), fl, pk = overall[p]
                fh.write('"%s" %s\n' % (p, ' '.join(fmt(v) for v in (pl, pc, x / big[1][0], xc / big[1][0], pk))))
    # per phase, for the figure: one block per policy (gnuplot index), phase number on x
    with open(out('RQ2', 'live-%s-phases.dat' % name), 'w', encoding='utf-8') as fh:
        for p in policies:
            fh.write('# %s\n# phase clients tps tps_ci pool pool_ci resp_mean resp_mean_ci p99 p99_ci failures\n' % p)
            for i, c in enumerate(PHASE_CLIENTS):
                (t, tc), (pl, pc), (rm, rmc), (p9, p9c), fl = per_phase[(p, i)]
                fh.write('%d %d %s\n' % (i, c, ' '.join(fmt(v) for v in (t, tc, pl, pc, rm, rmc, p9, p9c, fl))))
            fh.write('\n\n')
    # H2 at the saturated phases: controller vs the N* controller, against the predicted share
    if fits_key and fits_key in fits and ref:
        fit = fits[fits_key]
        lam, sg, kp = f(fit['lambda']), f(fit['sigma']), f(fit['kappa'])
        ns = nstar(sg, kp)
        pred_eta = usl(lam, sg, kp, n_eta(sg, kp)) / usl(lam, sg, kp, ns)
        print('  H2 (128 and 64 clients): predicted share X(N_eta)/X* = %.4f, eps 1%%: 0.99' % pred_eta)
        for p in policies:
            if p == 'usl-optimum':
                continue
            parts = []
            for i in (2, 3):
                (t, tc), (pl, _), _, (p9, _), _ = per_phase[(p, i)]
                (t0, t0c), (pl0, _), _, (p90, _), _ = per_phase[('usl-optimum', i)]
                parts.append('%d cl: X %.3f N %.2f (%.0f/%.0f) p99 %.2f' % (PHASE_CLIENTS[i], t / t0, pl / pl0, pl,
                                                                           pl0, p9 / p90))
            print('    %-28s %s' % (p, ' | '.join(parts)))
    return overall, per_phase


def rq2(fits):
    print('\n=== RQ2: live runs, clients 8 -> 32 -> 128 -> 64 -> 16, 2 min each')
    res = {}
    lp, lm = block('live-pg'), block('live-mysql')
    ca = 'metrics/ConcurrencyAdaptation'
    for wl in ('tpcc', 'oltpReadWrite'):
        res[('postgresql', 'hikari', wl)] = live('postgresql-hikari-' + wl,
                                                 os.path.join(lp, ca, 'postgresql-hikari-%s-phases.csv' % wl),
                                                 ('postgresql', 'dense', 'hikari', wl if wl != 'oltpReadWrite' else
                                                  'oltpReadWrite'), fits)
        res[('mysql', 'hikari', wl)] = live('mysql-hikari-' + wl,
                                            os.path.join(lm, ca, 'mysql-hikari-%s-phases.csv' % wl),
                                            ('mysql', 'dense', 'hikari', wl), fits,
                                            max_rep=6 if wl == 'oltpReadWrite' else None)
    for db, b in (('postgresql', block('live-pools-pg')), ('mysql', block('live-pools-mysql'))):
        for pool in ('dbcp2', 'agroal'):
            res[(db, pool, 'tpcc')] = live('%s-%s-tpcc' % (db, pool),
                                           os.path.join(b, ca, '%s-%s-tpcc-phases.csv' % (db, pool)),
                                           (db, 'dense', pool, 'tpcc'), fits)
    return res


# ------------------------------------------------------------------------------------------------ RQ3
def rq3():
    print('\n=== RQ3: instances sharing one database (max_connections 200), 1..6 instances')
    for db, name in (('postgresql', 'shared-pg'), ('mysql', 'shared-mysql')):
        b = block(name)
        for wl in ('readMostly', 'oltpReadWrite'):
            rows = read(os.path.join(b, 'metrics', 'SharedDatabase', '%s-%s-phases.csv' % (db, wl)))
            agg = defaultdict(list)
            label = {}
            for r in rows:
                agg[(r['policy'], int(r['instances']))].append(r)
                label[r['policy']] = r['resolved']
            policies = ['static-10', 'static-neta', 'static-nstar', 'usl-optimum', 'usl-response-time']
            print('\n--- %s %s (columns: tx/s, failed acquisitions, open connections, min instance tx/s)' % (db, wl))
            print('%-4s ' % 'inst' + ' '.join('%-30s' % ('%s(%s)' % (p, label.get(p, ''))) for p in policies))
            dat = []
            for k in range(1, 7):
                line = '%-4d ' % k
                drow = [k]
                for p in policies:
                    rs = agg.get((p, k), [])
                    if not rs:
                        line += '%-30s ' % '-'
                        drow += [float('nan')] * 3
                        continue
                    x, xc = mean_ci([f(r['throughput']) for r in rs])
                    fa = st.fmean([f(r['failed_acquisitions']) for r in rs])
                    oc = st.fmean([f(r['open_connections']) for r in rs])
                    mn = st.fmean([f(r['instance_throughput_min']) for r in rs])
                    line += '%8.0f %7.0f %4.0f %7.0f   ' % (x, fa, oc, mn)
                    drow += [x, xc, fa]
                print(line)
                dat.append(drow)
            hdr = ['instances'] + [c for p in policies for c in (p, p + '_ci', p + '_failed')]
            write_dat(out('RQ3', 'shared-%s-%s.dat' % (db, wl)), hdr, dat)


# ------------------------------------------------------------------------------------------------ RQ4, H5
def summary_table(path, title):
    print('\n--- ' + title)
    rows = read(path)
    for r in rows:
        print('  %-34s ph %s cl %4s pool %6.1f tx/s %8.1f +- %6.1f  R %7.2f ms  p99 %8.2f ms  fail %s' % (
            r['policy'], r['phase'], r['clients'], f(r['steady_pool']), f(r['tps']), f(r['tps_ci95']),
            f(r['response_mean_ms']), f(r['response_p99_ms']), r['failures']))


def rq4():
    print('\n=== RQ4: drift (TPC-C, 64 clients)')
    summary_table(os.path.join(block('drift-pg'), 'metrics/ConcurrencyAdaptation/postgresql-hikari-tpcc-summary.csv'),
                  'postgresql')
    summary_table(os.path.join(block('drift-mysql'), 'metrics/ConcurrencyAdaptation/mysql-hikari-tpcc-summary.csv'),
                  'mysql')


def h5():
    print('\n=== H5/K7: open arrivals, pool capped at N*, N_eta, N_0.05 (mean over reps)')
    for db, name in (('postgresql', 'open-pg'), ('mysql', 'open-mysql')):
        b = block(name)
        for wl in ('readMostly', 'oltpReadWrite'):
            rows = read(os.path.join(b, 'metrics', 'OpenArrival', '%s-%s-summary.csv' % (db, wl)))
            agg = defaultdict(list)
            for r in rows:
                agg[(r['cap'], r['pool_size'], f(r['load']))].append(r)
            print('\n--- %s %s' % (db, wl))
            print('  %-6s %4s %5s %9s %7s %8s %8s %8s %6s %7s %7s %7s' % (
                'cap', 'N', 'load', 'tx/s', 'util', 'R ms', 'p99 ms', 'p999 ms', 'fail', 'h5med', 'h5bias',
                'dl-win'))
            dat = defaultdict(list)
            for (cap, n, load), rs in sorted(agg.items(), key=lambda kv: (kv[0][0], kv[0][2])):
                m = lambda c: st.fmean([f(r[c]) for r in rs])
                print('  %-6s %4s %5.2f %9.1f %7.3f %8.3f %8.3f %8.3f %6.0f %7.3f %7.3f %7.0f' % (
                    cap, n, load, m('throughput'), m('utilization'), m('response_mean_ms'), m('response_p99_ms'),
                    m('response_p999_ms'), m('failures'), m('h5_median_error'), m('h5_bias'),
                    m('demand_limited_windows')))
                dat[cap].append([load, m('throughput'), m('response_mean_ms'), m('response_p99_ms'),
                                 m('response_p999_ms'), m('failures')])
            with open(out('H5', 'open-%s-%s.dat' % (db, wl)), 'w', encoding='utf-8') as fh:
                for cap in ('nstar', 'neta', 'n005'):
                    fh.write('# %s\n# load tps resp_mean p99 p999 failures\n' % cap)
                    for r in dat[cap]:
                        fh.write(' '.join(fmt(v) for v in r) + '\n')
                    fh.write('\n\n')


# ------------------------------------------------------------------------------------------------ L4, overhead, sim
def l4():
    print('\n=== L4: load profiles (JMH, 10 forks), mean over iterations and forks')
    for db, name in (('postgresql', 'profiles-pg'), ('mysql', 'profiles-mysql')):
        rows = read(glob.glob(os.path.join(block(name), 'metrics/jmh-results/LoadProfileBenchmark-*-iterations.csv'))[0])
        agg = defaultdict(list)
        for r in rows:
            agg[(r['workload'], r['profile'], r['policy'])].append(r)
        print('\n--- ' + db)
        for (wl, prof, pol), rs in sorted(agg.items()):
            m = lambda c: st.fmean([f(r[c]) for r in rs])
            print('  %-13s %-10s %-28s tx/s %8.1f pool %6.1f busy %6.1f p99 %8.2f ms fail %6.1f' % (
                wl, prof, pol, m('tps'), m('pool_mean'), m('busy_mean'), m('response_p99_ms'), m('failures')))


def misc():
    print('\n=== Overhead (JMH)')
    for r in read(os.path.join(block('overhead'), 'metrics/jmh-results/OverheadBenchmark.csv')):
        print('  %-28s %-5s %10.2f +- %8.2f %s' % (r['benchmark'], r['mode'], f(r['score']), f(r['score_error']),
                                                   r['unit']))
    print('\n=== Link checks (round trip and ceiling)')
    for b in sorted(glob.glob(os.path.join(RES, 'link-*'))):
        for r in read(os.path.join(b, 'metrics/LinkCheck/link-check.csv')):
            print('  %-40s %s' % (os.path.basename(b), ', '.join('%s=%s' % kv for kv in r.items() if kv[0] != 'server')))


if __name__ == '__main__':
    fits = rq1()
    rq2(fits)
    rq3()
    rq4()
    h5()
    l4()
    misc()
