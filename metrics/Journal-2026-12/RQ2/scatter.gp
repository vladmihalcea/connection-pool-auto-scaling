# Throughput against connections over whole live runs (5 phases, 10 minutes; mean of the repetitions, 95% interval),
# relative to the static 96-connection pool, HikariCP. Data: scatter-<database>-hikari-<workload>.dat.
load 'styles.gp'

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 1200,440 dynamic enhanced font "Arial,12"
        set output "scatter.svg"
    } else {
        set terminal pdfcairo size 7.16in,2.55in enhanced font "Arial,7"
        set output "scatter.pdf"
    }
    set multiplot
    set grid lc rgb '#DDDDDD'
    unset key
    files = "postgresql-hikari-tpcc postgresql-hikari-oltpReadWrite mysql-hikari-tpcc mysql-hikari-oltpReadWrite"
    titles = "'PostgreSQL tpcc' 'PostgreSQL oltpReadWrite' 'MySQL tpcc' 'MySQL oltpReadWrite (7 reps)'"
    do for [i=1:4] {
        eval panel(i, 0.33, 0.90)
        set border; set tics
        set xrange [0:72]; set xtics 0,16,64
        set yrange [0.5:1.05]; set ytics 0.5,0.1,1.0
        set xlabel "mean open connections"
        if (i == 1) { set ylabel "throughput / static-96"; set format y "%g" } else { unset ylabel; set format y "" }
        set title word(titles, i)
        f = sprintf('scatter-%s.dat', word(files, i))
        plot for [w=1:10] f u (strcol(1) eq P[w] ? $2 : 1/0):4:5 w yerrorbars pt PT[w] ps 0.6 lw LW[w] lc rgb C[w] notitle
    }
    eval panel(1, 0.02, 0.13)
    set rmargin at screen 0.99
    unset border; unset tics; unset xlabel; unset ylabel; unset title
    set key center center horizontal maxrows 2 samplen 1 width -2
    set xrange [0:1]; set yrange [0:1]
    plot for [w=1:10] NaN w p pt PT[w] ps 0.6 lc rgb C[w] t T[w]
    unset key
    unset multiplot
    set output
}
