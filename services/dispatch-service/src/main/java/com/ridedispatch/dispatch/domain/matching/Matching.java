package com.ridedispatch.dispatch.domain.matching;

import java.util.Arrays;

/**
 * Assigns requests (rows) to drivers (columns) given {@code cost[request][driver]}, e.g. the pickup ETA. A cost of
 * {@link Double#POSITIVE_INFINITY} forbids a pair (driver out of range). Both methods return, per request, the
 * index of its driver or {@link #UNASSIGNED}; no driver is used twice.
 */
public final class Matching {

    public static final int UNASSIGNED = -1;

    private Matching() {
    }

    /**
     * What sequential dispatch does: requests in the given (arrival) order each take the cheapest driver still free.
     * O(n·m).
     */
    public static int[] greedy(double[][] cost) {
        int drivers = columns(cost);
        boolean[] taken = new boolean[drivers];
        int[] assignment = new int[cost.length];
        for (int r = 0; r < cost.length; r++) {
            int best = UNASSIGNED;
            for (int d = 0; d < drivers; d++) {
                if (!taken[d] && cost[r][d] != Double.POSITIVE_INFINITY && (best == UNASSIGNED || cost[r][d] < cost[r][best])) {
                    best = d;
                }
            }
            assignment[r] = best;
            if (best != UNASSIGNED) {
                taken[best] = true;
            }
        }
        return assignment;
    }

    /**
     * Optimal batch assignment: first the most requests served, then the least total cost (Hungarian algorithm with
     * potentials, O(n²·m) for n ≤ m; the matrix is transposed when there are more requests than drivers).
     * Forbidden pairs get a penalty larger than any sum of real costs, so they are used only when unavoidable for a
     * full assignment, and are then reported as {@link #UNASSIGNED}.
     */
    public static int[] optimal(double[][] cost) {
        int requests = cost.length;
        int drivers = columns(cost);
        if (requests == 0 || drivers == 0) {
            int[] none = new int[requests];
            Arrays.fill(none, UNASSIGNED);
            return none;
        }
        double finiteSum = 0;
        for (double[] row : cost) {
            for (double c : row) {
                if (c != Double.POSITIVE_INFINITY) {
                    if (c < 0 || Double.isNaN(c)) {
                        throw new IllegalArgumentException("costs must be non-negative numbers");
                    }
                    finiteSum += c;
                }
            }
        }
        double penalty = finiteSum + 1;   // > any total of real costs: maximise the number of real pairs first
        boolean transpose = requests > drivers;
        int n = transpose ? drivers : requests;
        int m = transpose ? requests : drivers;
        double[][] a = new double[n][m];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < m; j++) {
                double c = transpose ? cost[j][i] : cost[i][j];
                a[i][j] = c == Double.POSITIVE_INFINITY ? penalty : c;
            }
        }
        int[] rowOfColumn = hungarian(a, n, m);
        int[] assignment = new int[requests];
        Arrays.fill(assignment, UNASSIGNED);
        for (int j = 0; j < m; j++) {
            int i = rowOfColumn[j];
            if (i == UNASSIGNED) {
                continue;
            }
            int request = transpose ? j : i;
            int driver = transpose ? i : j;
            if (cost[request][driver] != Double.POSITIVE_INFINITY) {
                assignment[request] = driver;
            }
        }
        return assignment;
    }

    /** Total cost of the assigned pairs. */
    public static double totalCost(double[][] cost, int[] assignment) {
        double total = 0;
        for (int r = 0; r < assignment.length; r++) {
            if (assignment[r] != UNASSIGNED) {
                total += cost[r][assignment[r]];
            }
        }
        return total;
    }

    public static int assignedCount(int[] assignment) {
        return (int) Arrays.stream(assignment).filter(d -> d != UNASSIGNED).count();
    }

    /**
     * Shortest augmenting paths with row/column potentials, for an n×m matrix with n ≤ m; every row is assigned.
     * Arrays are 1-based internally (index 0 is the virtual start column). Returns, per column, its row or
     * {@link #UNASSIGNED}.
     */
    private static int[] hungarian(double[][] a, int n, int m) {
        double[] u = new double[n + 1];
        double[] v = new double[m + 1];
        int[] p = new int[m + 1];      // p[j]: row (1-based) matched to column j, 0 = none
        int[] way = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            p[0] = i;
            int j0 = 0;
            double[] minv = new double[m + 1];
            Arrays.fill(minv, Double.POSITIVE_INFINITY);
            boolean[] used = new boolean[m + 1];
            do {
                used[j0] = true;
                int i0 = p[j0];
                double delta = Double.POSITIVE_INFINITY;
                int j1 = 0;
                for (int j = 1; j <= m; j++) {
                    if (!used[j]) {
                        double cur = a[i0 - 1][j - 1] - u[i0] - v[j];
                        if (cur < minv[j]) {
                            minv[j] = cur;
                            way[j] = j0;
                        }
                        if (minv[j] < delta) {
                            delta = minv[j];
                            j1 = j;
                        }
                    }
                }
                for (int j = 0; j <= m; j++) {
                    if (used[j]) {
                        u[p[j]] += delta;
                        v[j] -= delta;
                    } else {
                        minv[j] -= delta;
                    }
                }
                j0 = j1;
            } while (p[j0] != 0);
            do {
                int j1 = way[j0];
                p[j0] = p[j1];
                j0 = j1;
            } while (j0 != 0);
        }
        int[] rowOfColumn = new int[m];
        for (int j = 1; j <= m; j++) {
            rowOfColumn[j - 1] = p[j] == 0 ? UNASSIGNED : p[j] - 1;
        }
        return rowOfColumn;
    }

    private static int columns(double[][] cost) {
        int drivers = cost.length == 0 ? 0 : cost[0].length;
        for (double[] row : cost) {
            if (row.length != drivers) {
                throw new IllegalArgumentException("cost matrix rows must have equal length");
            }
        }
        return drivers;
    }
}
