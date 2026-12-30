package com.ridedispatch.dispatch.domain.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** The batched assignment is optimal (checked by brute force on small instances); greedy is valid but not. */
class MatchingProperties {

    @Provide
    Arbitrary<double[][]> costs() {
        Arbitrary<Double> cell = Arbitraries.frequencyOf(
                net.jqwik.api.Tuple.of(4, Arbitraries.integers().between(0, 50).map(Integer::doubleValue)),
                net.jqwik.api.Tuple.of(1, Arbitraries.just(Double.POSITIVE_INFINITY)));   // out of range
        return Combinators.combine(Arbitraries.integers().between(0, 5), Arbitraries.integers().between(0, 6))
                .flatAs((rows, cols) -> cell.array(double[].class).ofSize(cols).array(double[][].class).ofSize(rows));
    }

    /** Best (most pairs, then lowest cost) over every partial assignment. */
    private static double[] bruteForce(double[][] cost, int row, Set<Integer> used, int count, double total, double[] best) {
        if (row == cost.length) {
            if (count > best[0] || (count == best[0] && total < best[1])) {
                best[0] = count;
                best[1] = total;
            }
            return best;
        }
        bruteForce(cost, row + 1, used, count, total, best);   // leave this request unassigned
        for (int d = 0; d < cost[row].length; d++) {
            if (!used.contains(d) && cost[row][d] != Double.POSITIVE_INFINITY) {
                used.add(d);
                bruteForce(cost, row + 1, used, count + 1, total + cost[row][d], best);
                used.remove(d);
            }
        }
        return best;
    }

    private static void assertValid(double[][] cost, int[] assignment) {
        assertThat(assignment).hasSize(cost.length);
        Set<Integer> drivers = new HashSet<>();
        for (int r = 0; r < assignment.length; r++) {
            if (assignment[r] != Matching.UNASSIGNED) {
                assertThat(drivers.add(assignment[r])).as("driver used twice").isTrue();
                assertThat(cost[r][assignment[r]]).as("forbidden pair used").isNotEqualTo(Double.POSITIVE_INFINITY);
            }
        }
    }

    @Property(tries = 2_000)
    void theBatchedAssignmentIsOptimal(@ForAll("costs") double[][] cost) {
        int[] optimal = Matching.optimal(cost);
        assertValid(cost, optimal);

        double[] best = bruteForce(cost, 0, new HashSet<>(), 0, 0, new double[] {-1, Double.POSITIVE_INFINITY});
        assertThat(Matching.assignedCount(optimal)).as("pairs in %s", Arrays.deepToString(cost)).isEqualTo((int) best[0]);
        assertThat(Matching.totalCost(cost, optimal)).as("cost in %s", Arrays.deepToString(cost)).isCloseTo(best[1], within(1e-9));
    }

    @Property(tries = 2_000)
    void greedyIsValidAndNeverBeatsTheBatchedAssignment(@ForAll("costs") double[][] cost) {
        int[] greedy = Matching.greedy(cost);
        int[] optimal = Matching.optimal(cost);
        assertValid(cost, greedy);

        assertThat(Matching.assignedCount(optimal)).isGreaterThanOrEqualTo(Matching.assignedCount(greedy));
        if (Matching.assignedCount(optimal) == Matching.assignedCount(greedy)) {
            assertThat(Matching.totalCost(cost, optimal)).isLessThanOrEqualTo(Matching.totalCost(cost, greedy) + 1e-9);
        }
    }
}
