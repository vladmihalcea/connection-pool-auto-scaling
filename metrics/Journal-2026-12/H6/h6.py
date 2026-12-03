"""H6 / K9: search-based tuning replayed on the Hostner dense sweeps (15 Dec 2026).

Step 1 (curves/): the replay reads JMH-format CSVs, but the analysis uses the throughput inside the measured window
(window_tps of the latency CSVs), since JMH's score inflates slow workloads at small pools. This script writes one
curve per sweep file, the mean window_tps over the forks at each pool size, in the format the replay reads:

    python h6.py curves <out-dir> <sweep>/metrics/jmh-results/ThroughputVsPoolSizeBenchmark-dense-*-latency.csv

Step 2: SearchReplayExperimentTest, run from a working directory whose metrics/jmh-results holds those curves
(defaults: 200 windows, 100 seeds, 2% noise, the five adaptive policies and, since 24 Dec, static-cap, a pool fixed at
the largest size):

    java -cp core/target/test-classes;core/target/classes;<test classpath> \
         com.vladmihalcea.phd.pool.testbed.TestbedMain SearchReplayExperimentTest

Step 3 (score, as planned before the campaign): per curve, the median number of windows (each window measures one pool size) until a run stays
within 5% of the best throughput, a run that never does counting as infinite; H6 holds on a curve when usl-plateau
needs fewer than both hill climbing and the genetic algorithm:

    python h6.py score search-replay-runs.csv search-replay-summary.csv

This score has no condition on the pool size, so static-cap meets it in its first window on all 33 curves. The paper
uses the corrected score (settled_window_<k> and settled_sizes_<k> of the runs file, added on 24 Dec), printed by
section 8 of ../review_checks.py. The other columns are identical to the replay of 15 Dec.
"""
import collections
import csv
import math
import os
import statistics as st
import sys


def curves(out, files):
    for f in files:
        g = collections.defaultdict(list)
        for r in csv.DictReader(open(f)):
            g[(r['pool'], r['workload'], int(r['poolSize']))].append(float(r['window_tps']))
        name = os.path.basename(f).replace('-latency.csv', '.csv')
        with open(os.path.join(out, name), 'w', newline='') as o:
            w = csv.writer(o)
            w.writerow(['pool', 'poolSize', 'workload', 'mode', 'score', 'forks'])
            for (p, wl, n), v in sorted(g.items()):
                w.writerow([p, n, wl, 'thrpt', '%.3f' % st.mean(v), len(v)])


def score(runs_csv, summary_csv):
    runs = collections.defaultdict(list)
    for r in csv.DictReader(open(runs_csv)):
        w = int(float(r['windows_to_5pct']))
        runs[(r['source'], r['pool'], r['workload'], r['policy'])].append(math.inf if w < 0 else w)
    keys = sorted({k[:3] for k in runs})

    def med(k):
        return st.median(runs[k])

    for usl in ('usl-plateau', 'usl-response-time', 'usl-optimum'):
        both = [c for c in keys if med(c + (usl,)) < min(med(c + ('genetic',)), med(c + ('hill-climb',)))]
        print(f'{usl}: fewer windows to 5% than both search baselines on {len(both)} of {len(keys)} curves')
    print('policy             curves reaching 5%  median windows [range]  distinct sizes  final share')
    summary = collections.defaultdict(list)
    for r in csv.DictReader(open(summary_csv)):
        summary[r['policy']].append(r)
    for p in ('genetic', 'hill-climb', 'usl-plateau', 'usl-response-time', 'usl-optimum'):
        m = [med(c + (p,)) for c in keys]
        fin = [x for x in m if x < math.inf]
        d = [float(r['distinct_sizes']) for r in summary[p]]
        s = [float(r['final_share']) for r in summary[p]]
        print(f'{p:18s} {len(fin):2d}/{len(m)}  {st.median(fin):5.1f} [{min(fin):.0f}-{max(fin):.0f}]'
              f'  {st.median(d):5.1f}  {st.median(s):.3f} [{min(s):.3f}-{max(s):.3f}]')


if __name__ == '__main__':
    if sys.argv[1] == 'curves':
        curves(sys.argv[2], sys.argv[3:])
    else:
        score(sys.argv[2], sys.argv[3])
