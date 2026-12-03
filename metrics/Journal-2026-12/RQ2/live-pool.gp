# Steady pool size per phase of the live runs (clients 8, 32, 128, 64, 16 for 2 minutes each; mean of the repetitions),
# HikariCP. Data: live-<database>-hikari-<workload>-phases.dat (gnuplot index = policy, see styles.gp).
load 'styles.gp'
SHOW = "1 3 4 5 6 7 8 9"   # policies drawn (static-10 and reactive stay at about 10 connections and are omitted)

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 1200,420 dynamic enhanced font "Arial,12"
        set output "live-pool.svg"
    } else {
        set terminal pdfcairo size 7.16in,2.5in enhanced font "Arial,7"
        set output "live-pool.pdf"
    }
    set multiplot
    set grid ytics lc rgb '#DDDDDD'
    set xrange [-0.3:4.3]
    set yrange [0:100]
    set xtics ("8" 0, "32" 1, "128" 2, "64" 3, "16" 4)
    unset key
    files = "postgresql-hikari-tpcc postgresql-hikari-oltpReadWrite mysql-hikari-tpcc mysql-hikari-oltpReadWrite"
    titles = "'PostgreSQL tpcc' 'PostgreSQL oltpReadWrite' 'MySQL tpcc' 'MySQL oltpReadWrite (7 reps)'"
    do for [i=1:4] {
        eval panel(i, 0.33, 0.90)
        set border; set tics; set xtics ("8" 0, "32" 1, "128" 2, "64" 3, "16" 4); set ytics 0,20,100
        set xlabel "clients (phase order)"
        if (i == 1) { set ylabel "steady pool size"; set format y "%g" } else { unset ylabel; set format y "" }
        set title word(titles, i)
        f = sprintf('live-%s-phases.dat', word(files, i))
        plot for [w in SHOW] f i IDX[w+0] u 1:5 w lp pt PT[w+0] ps 0.5 lw LW[w+0] lc rgb C[w+0] notitle
    }
    # legend strip
    eval panel(1, 0.02, 0.13)
    set rmargin at screen 0.99
    unset border; unset tics; unset xlabel; unset ylabel; unset title
    set key center center horizontal maxrows 2 samplen 1.5 width -2
    set xrange [0:1]; set yrange [0:1]
    plot for [w in SHOW] NaN w lp pt PT[w+0] ps 0.5 lw LW[w+0] lc rgb C[w+0] t T[w+0]
    unset key
    unset multiplot
    set output
}
