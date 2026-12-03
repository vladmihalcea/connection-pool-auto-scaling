# Instances sharing one database (max_connections 200): total throughput (top) and failed acquisitions (bottom) in the
# measured second half (30 s) of each one-minute phase, against the number of instances, mean of the repetitions. Data: shared-<database>-<workload>.dat, columns
# instances, then per policy (tps, ci, failed): static-10 2-4, static-neta 5-7, static-nstar 8-10, usl-optimum 11-13,
# usl-response-time 14-16.
array T[5] = ['static-10', 'static N_{/Symbol h}', 'static N*', 'usl-optimum', 'usl-response-time']
array C[5] = ['#9E9E9E', '#1565C0', '#C62828', '#F9A825', '#2E7D32']
array PT[5] = [4, 5, 7, 9, 11]
array LW[5] = [1.0, 1.8, 1.2, 1.0, 1.0]
PL = 0.075; PR = 0.99; GAP = 0.04
PW = (PR - PL - 3 * GAP) / 4
panel(i, b, t) = sprintf('set lmargin at screen %f; set rmargin at screen %f; set bmargin at screen %f; set tmargin at screen %f', \
                         PL + (i - 1) * (PW + GAP), PL + (i - 1) * (PW + GAP) + PW, b, t)

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 1200,600 dynamic enhanced font "Arial,12"
        set output "shared.svg"
    } else {
        set terminal pdfcairo size 7.16in,3.4in enhanced font "Arial,8"
        set output "shared.pdf"
    }
    set multiplot
    set grid lc rgb '#DDDDDD'
    unset key
    files = "postgresql-readMostly postgresql-oltpReadWrite mysql-readMostly mysql-oltpReadWrite"
    titles = "'PostgreSQL readMostly' 'PostgreSQL oltpReadWrite' 'MySQL readMostly' 'MySQL oltpReadWrite'"
    do for [i=1:4] {
        f = sprintf('shared-%s.dat', word(files, i))
        eval panel(i, 0.56, 0.93)
        set border; set tics; set xrange [0.7:6.3]; set xtics 1,1,6; set format x ""; unset xlabel
        set autoscale y; set yrange [0:*]; set format y ((i == 1 || i == 3) ? "%.0s%c" : "%g")
        set ylabel (i == 1 ? "total throughput (tx/s)" : "")
        set title word(titles, i)
        plot for [k=1:5] f u 1:(column(2 + 3 * (k - 1))) w lp pt PT[k] ps 0.5 lw LW[k] lc rgb C[k] notitle
        eval panel(i, 0.20, 0.53)
        unset title
        set format x "%g"; set xlabel "instances"
        set yrange [0:400]; set format y "%g"
        set ylabel (i == 1 ? "failed acquisitions in 30 s" : "")
        plot for [k=1:5] f u 1:(column(4 + 3 * (k - 1))) w lp pt PT[k] ps 0.5 lw LW[k] lc rgb C[k] notitle
    }
    eval panel(1, 0.01, 0.08)
    set rmargin at screen 0.99
    unset border; unset tics; unset xlabel; unset ylabel; unset title
    set key center center horizontal maxrows 1 samplen 1.5 width -1
    set xrange [0:1]; set yrange [0:1]
    plot for [k=1:5] NaN w lp pt PT[k] ps 0.5 lw LW[k] lc rgb C[k] t T[k]
    unset key
    unset multiplot
    set output
}
