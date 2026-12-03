# Throughput against pool size, measured (10 forks) and USL fit, HikariCP, both databases (Hostner K1 sweeps).
# Each curve is normalized by its measured peak. Data: curve-<database>-<workload>.dat from aggregate.py.
blue = '#1565C0'; green = '#2E7D32'; red = '#C62828'; amber = '#F9A825'; purple = '#6A1B9A'

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 1100,420 dynamic enhanced font "Arial,12"
        set output "curves.svg"
    } else {
        set terminal pdfcairo size 7.16in,2.6in enhanced font "Arial,8"
        set output "curves.pdf"
    }
    set multiplot layout 1,2
    set grid ytics lc rgb '#DDDDDD'
    set ylabel "throughput / measured peak"
    set xlabel "pool size N (connections)"
    set yrange [0:1.05]
    set key bottom right samplen 1.5 spacing 1.1
    set arrow 1 from graph 0, first 0.95 to graph 1, first 0.95 nohead dt 2 lc rgb '#888888'

    set title "PostgreSQL 18.6"
    set xrange [0:96]
    set xtics 0,16,96
    plot 'curve-postgresql-readMostly.dat' u 1:2 w p pt 7 ps 0.35 lc rgb blue t 'readMostly', \
         '' u 1:4 w l lw 1.5 lc rgb blue notitle, \
         'curve-postgresql-longTx.dat' u 1:2 w p pt 9 ps 0.4 lc rgb amber t 'longTx', \
         '' u 1:4 w l lw 1.5 lc rgb amber notitle, \
         'curve-postgresql-oltpReadWrite.dat' u 1:2 w p pt 5 ps 0.35 lc rgb green t 'oltpReadWrite', \
         '' u 1:4 w l lw 1.5 lc rgb green notitle, \
         'curve-postgresql-tpcc.dat' u 1:2 w p pt 13 ps 0.4 lc rgb red t 'tpcc', \
         '' u 1:4 w l lw 1.5 lc rgb red notitle

    set title "MySQL 8.4 (tuned)"
    set xrange [0:128]
    set xtics 0,16,128
    unset ylabel
    plot 'curve-mysql-readMostly.dat' u 1:2 w p pt 7 ps 0.35 lc rgb blue t 'readMostly', \
         '' u 1:4 w l lw 1.5 lc rgb blue notitle, \
         'curve-mysql-oltpReadWrite.dat' u 1:2 w p pt 5 ps 0.35 lc rgb green t 'oltpReadWrite', \
         '' u 1:4 w l lw 1.5 lc rgb green notitle, \
         'curve-mysql-tpcc.dat' u 1:2 w p pt 13 ps 0.4 lc rgb red t 'tpcc', \
         '' u 1:4 w l lw 1.5 lc rgb red notitle
    unset multiplot
    unset arrow 1
    set output
}
