# Shared policy styles and the panel layout of the RQ2 figures (loaded by live-pool.gp and scatter.gp).
# policy names as in the data files; titles for the legend; colors from the Material palette of Gnuplot_template.txt
array P[10] = ['static-96', 'static-10', 'usl-optimum', 'usl-plateau', 'usl-response-time', \
               'usl-response-time@eps:0.01', 'pid', 'hill-climb', 'genetic', 'reactive']
array T[10] = ['static-96', 'static-10', 'usl-optimum (N*)', 'usl-plateau (N_{/Symbol h})', 'usl-response-time', \
               'usl-response-time, {/Symbol e} = 1%', 'pid', 'hill-climb', 'genetic', 'reactive']
array C[10] = ['#424242', '#9E9E9E', '#C62828', '#1565C0', '#2E7D32', '#81C784', '#F9A825', '#6A1B9A', '#00838F', '#E57373']
array PT[10] = [6, 4, 7, 5, 9, 11, 13, 8, 3, 12]
array LW[10] = [1.0, 1.0, 1.2, 1.8, 1.2, 1.2, 1.0, 1.0, 1.0, 1.0]
# gnuplot index of each policy in the phases files (alphabetical order of the policies)
array IDX[10] = [5, 4, 6, 7, 8, 9, 2, 1, 0, 3]

# four panels side by side, a legend strip below
PL = 0.06; PR = 0.99; GAP = 0.035
PW = (PR - PL - 3 * GAP) / 4
panel(i, b, t) = sprintf('set lmargin at screen %f; set rmargin at screen %f; set bmargin at screen %f; set tmargin at screen %f', \
                         PL + (i - 1) * (PW + GAP), PL + (i - 1) * (PW + GAP) + PW, b, t)
