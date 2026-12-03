# Open (Poisson) arrivals with the pool capped at N*, N_eta, and N_0.05: mean response time (solid) and p99 (broken
# lines) against the offered load as a share of the peak of the calibration fit. Data: open-<database>-<workload>.dat, gnuplot index
# 0 nstar, 1 neta, 2 n005; columns load tps resp_mean p99 p999 failures.
array T[3] = ['cap N*', 'cap N_{/Symbol h}', 'cap N_{0.05}']
array C[3] = ['#C62828', '#1565C0', '#F9A825']
array PT[3] = [6, 5, 9]
array PS[3] = [0.75, 0.45, 0.45]   # the N* circles are open and larger, since N_eta often covers them
array DT[3] = [2, 3, 4]
array LW[3] = [2.4, 1.3, 1.3]
PL = 0.065; PR = 0.99; GAP = 0.035
PW = (PR - PL - 3 * GAP) / 4
panel(i, b, t) = sprintf('set lmargin at screen %f; set rmargin at screen %f; set bmargin at screen %f; set tmargin at screen %f', \
                         PL + (i - 1) * (PW + GAP), PL + (i - 1) * (PW + GAP) + PW, b, t)

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 1200,420 dynamic enhanced font "Arial,12"
        set output "open.svg"
    } else {
        set terminal pdfcairo size 7.16in,2.45in enhanced font "Arial,8"
        set output "open.pdf"
    }
    set multiplot
    set grid lc rgb '#DDDDDD'
    unset key
    files = "postgresql-readMostly postgresql-oltpReadWrite mysql-readMostly mysql-oltpReadWrite"
    titles = "'PostgreSQL readMostly' 'PostgreSQL oltpReadWrite' 'MySQL readMostly' 'MySQL oltpReadWrite'"
    do for [i=1:4] {
        eval panel(i, 0.30, 0.90)
        set border; set tics
        set logscale y; set yrange [0.2:3000]
        set xrange [0.25:1.0]; set xtics 0.3,0.1,0.9
        set xlabel "offered load / calibrated peak"
        if (i == 1) { set ylabel "response time (ms)"; set format y "10^{%T}" } else { unset ylabel; set format y "" }
        set title word(titles, i)
        f = sprintf('open-%s.dat', word(files, i))
        plot for [k=1:3] f i (k - 1) u 1:3 w lp pt PT[k] ps PS[k] lw LW[k] lc rgb C[k] notitle, \
             for [k=1:3] f i (k - 1) u 1:4 w l dt DT[k] lw 0.8 * LW[k] lc rgb C[k] notitle
    }
    eval panel(1, 0.01, 0.10)
    set rmargin at screen 0.99
    unset border; unset tics; unset xlabel; unset ylabel; unset title; unset logscale y
    set key center center horizontal maxrows 1 samplen 2 width -1
    set xrange [0:1]; set yrange [0:1]
    plot for [k=1:3] NaN w lp pt PT[k] ps PS[k] lw LW[k] lc rgb C[k] t T[k].' mean', \
         for [k=1:3] NaN w l dt DT[k] lw 0.8 * LW[k] lc rgb C[k] t T[k].' p99'
    unset key
    unset multiplot
    set output
}
