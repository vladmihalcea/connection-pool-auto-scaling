# Measured plateau start N_0.05 over the fitted N*, against the shape number psi = (sigma - kappa) / sqrt(kappa (1 - sigma)),
# with the closed form (B - sqrt(B^2 - 4)) / 2, B = (2 + s) / (1 - eps) - s, and the bound for psi >= 0 (0.724 at
# eps = 5%); s below is psi (gamma is Gunther's name for the third USL parameter).
# Data: ratio-vs-s.dat from aggregate.py (curves whose fitted N* lies inside the sweep).
blue = '#1565C0'; red = '#C62828'; grey = '#555555'
eps = 0.05
B(s) = (2 + s) / (1 - eps) - s
r(s) = (B(s) - sqrt(B(s)**2 - 4)) / 2
is5(e) = abs(e - eps) < 1e-6

do for [fmt in "svg pdf"] {
    if (fmt eq "svg") {
        set terminal svg size 620,430 dynamic enhanced font "Arial,12"
        set output "ratio.svg"
    } else {
        set terminal pdfcairo size 3.5in,2.45in enhanced font "Arial,8"
        set output "ratio.pdf"
    }
    set logscale x
    set xrange [0.08:20]
    set yrange [0.2:1.2]
    set grid lc rgb '#DDDDDD'
    set xlabel "shape number {/Symbol y}"
    set ylabel "measured N_{0.05} / fitted N*"
    set key top right samplen 1.5
    set arrow 1 from graph 0, first r(0) to graph 1, first r(0) nohead dt 3 lc rgb grey
    set label 1 sprintf("bound for {/Symbol y \263} 0: %.3f", r(0)) at 0.3, first r(0) + 0.04 tc rgb grey
    plot r(x) w l lw 1.5 lc rgb grey t 'closed form', \
         'ratio-vs-s.dat' u ((strcol(1) eq 'postgresql' && is5($5)) ? $6 : 1/0):7 w p pt 7 ps 0.6 lc rgb blue t 'PostgreSQL', \
         '' u ((strcol(1) eq 'mysql' && strcol(2) eq 'dense' && is5($5)) ? $6 : 1/0):7 w p pt 5 ps 0.6 lc rgb red t 'MySQL tuned', \
         '' u ((strcol(1) eq 'mysql' && strcol(2) eq 'default' && is5($5)) ? $6 : 1/0):7 w p pt 4 ps 0.6 lc rgb red t 'MySQL default'
    unset arrow 1
    unset label 1
    set output
}
