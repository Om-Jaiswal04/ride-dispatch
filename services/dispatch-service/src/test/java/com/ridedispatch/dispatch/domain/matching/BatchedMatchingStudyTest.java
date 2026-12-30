package com.ridedispatch.dispatch.domain.matching;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Greedy (sequential, today) versus batched optimal assignment, on reproducible snapshots of central Bengaluru:
 * N open requests and M free drivers at one instant, pickup ETA = straight-line distance × 1.35 road factor at
 * 6 m/s (pricing-service's defaults), drivers beyond the 5 km search radius ineligible. 30% of requests come from
 * a hotspot. Results are in BENCHMARKS.md / ADR-0022; this test asserts what they show and prints the table (see
 * the test report's standard output).
 *
 * <p>Finding: with as many drivers as requests, greedy's first-come choices strand some riders (no free driver left
 * within range) and batching serves them all, at about the same mean pickup; with spare drivers everyone is served
 * either way and batching shortens the mean pickup by roughly a tenth and the p95 by more.
 */
class BatchedMatchingStudyTest {

    private static final double MIN_LAT = 12.93;
    private static final double MIN_LNG = 77.57;
    private static final double SPAN = 0.06;
    private static final GeoPoint HOTSPOT = GeoPoint.of(12.9784, 77.5718);   // ~ a busy railway station
    private static final double ROAD_FACTOR = 1.35;
    private static final double SPEED_MPS = 6;
    private static final double MAX_RADIUS_METERS = 5_000;
    private static final int TRIALS = 100;

    private record Result(double greedyMean, double optimalMean, double greedyP95, double optimalP95,
                          double greedyUnserved, double optimalUnserved, double solveMillisMedian) {
    }

    private static GeoPoint uniform(Random random) {
        return GeoPoint.of(MIN_LAT + random.nextDouble() * SPAN, MIN_LNG + random.nextDouble() * SPAN);
    }

    private static GeoPoint request(Random random) {
        if (random.nextDouble() < 0.3) {   // within ~800 m of the hotspot
            return GeoPoint.of(HOTSPOT.lat() + (random.nextDouble() - 0.5) * 0.0144,
                    HOTSPOT.lng() + (random.nextDouble() - 0.5) * 0.0144);
        }
        return uniform(random);
    }

    private static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) {
            return 0;
        }
        double[] sorted = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return sorted[(int) Math.min(sorted.length - 1, Math.ceil(p * sorted.length) - 1)];
    }

    private static Result study(int requests, int drivers, long seed) {
        Random random = new Random(seed);
        List<Double> greedyEtas = new ArrayList<>();
        List<Double> optimalEtas = new ArrayList<>();
        long greedyUnserved = 0;
        long optimalUnserved = 0;
        double[] solveMillis = new double[TRIALS];
        for (int t = 0; t < TRIALS; t++) {
            GeoPoint[] riders = new GeoPoint[requests];
            GeoPoint[] cars = new GeoPoint[drivers];
            Arrays.setAll(riders, i -> request(random));
            Arrays.setAll(cars, i -> uniform(random));
            double[][] eta = new double[requests][drivers];
            for (int r = 0; r < requests; r++) {
                for (int d = 0; d < drivers; d++) {
                    double meters = riders[r].distanceMetersTo(cars[d]);
                    eta[r][d] = meters > MAX_RADIUS_METERS ? Double.POSITIVE_INFINITY : meters * ROAD_FACTOR / SPEED_MPS;
                }
            }
            int[] greedy = Matching.greedy(eta);   // rows are in (random) arrival order
            long start = System.nanoTime();
            int[] optimal = Matching.optimal(eta);
            solveMillis[t] = (System.nanoTime() - start) / 1e6;
            // Per snapshot: never fewer riders served; with as many served, never more total pickup time. (The
            // batch may serve an extra rider with a long pickup, so totals across snapshots are not comparable.)
            assertThat(Matching.assignedCount(optimal)).isGreaterThanOrEqualTo(Matching.assignedCount(greedy));
            if (Matching.assignedCount(optimal) == Matching.assignedCount(greedy)) {
                assertThat(Matching.totalCost(eta, optimal)).isLessThanOrEqualTo(Matching.totalCost(eta, greedy) + 1e-6);
            }
            for (int r = 0; r < requests; r++) {
                if (greedy[r] == Matching.UNASSIGNED) {
                    greedyUnserved++;
                } else {
                    greedyEtas.add(eta[r][greedy[r]]);
                }
                if (optimal[r] == Matching.UNASSIGNED) {
                    optimalUnserved++;
                } else {
                    optimalEtas.add(eta[r][optimal[r]]);
                }
            }
        }
        Arrays.sort(solveMillis);
        return new Result(
                greedyEtas.stream().mapToDouble(Double::doubleValue).average().orElse(0),
                optimalEtas.stream().mapToDouble(Double::doubleValue).average().orElse(0),
                percentile(greedyEtas, 0.95), percentile(optimalEtas, 0.95),
                (double) greedyUnserved / TRIALS, (double) optimalUnserved / TRIALS, solveMillis[TRIALS / 2]);
    }

    @Test
    void batchingServesEveryoneWhenSupplyIsTightAndShortensPickupsWhenNot() {
        StringBuilder table = new StringBuilder("""
                | Requests in batch | Free drivers | Greedy mean / p95 ETA | Batched mean / p95 ETA | Mean saved | Unserved greedy / batched | Solve time (median) |
                |---|---|---|---|---|---|---|
                """);
        List<String> problems = new ArrayList<>();
        for (int requests : new int[] {20, 50, 100}) {
            for (double supply : new double[] {1.0, 1.5, 3.0}) {
                int drivers = (int) Math.round(requests * supply);
                Result r = study(requests, drivers, 31L * requests + drivers);
                double saved = 1 - r.optimalMean() / r.greedyMean();
                table.append(String.format(Locale.ROOT, "| %d | %d (%.1f×) | %.0f s / %.0f s | %.0f s / %.0f s | %.0f%% | %.2f / %.2f | %.2f ms |%n",
                        requests, drivers, supply, r.greedyMean(), r.greedyP95(), r.optimalMean(), r.optimalP95(),
                        saved * 100, r.greedyUnserved(), r.optimalUnserved(), r.solveMillisMedian()));

                if (supply == 1.0 && !(r.optimalUnserved() < r.greedyUnserved())) {
                    problems.add(requests + " requests, tight supply: batching should serve riders greedy strands");
                }
                if (supply > 1.0 && requests >= 50 && saved < 0.05) {
                    problems.add(requests + " requests, " + supply + "x supply: expected >= 5% shorter mean pickup, got " + saved);
                }
            }
        }
        System.out.println(table);
        assertThat(problems).isEmpty();
    }
}
