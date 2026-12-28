package com.ridedispatch.pricing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Surge for one city, one step at a time (docs/PLAN.md §8.7). Pure and deterministic: the stream processor owns
 * state and time, this owns the maths.
 *
 * <ol>
 *   <li><b>Raw:</b> {@code ratio = demand / max(supply, 1)} over the window; {@code raw = clamp(1, max,
 *       1 + sensitivity × (ratio − threshold))}, and 1 when demand is below {@code minDemand} (one request in an empty
 *       cell is noise, not a market signal).</li>
 *   <li><b>Smoothed:</b> {@code s' = α·raw + (1 − α)·s} (s = 1 when absent), so prices move gradually; values within
 *       0.01 of 1 are dropped — the cell is no longer surging.</li>
 *   <li><b>Effective:</b> {@code max(own, 1 + spill × (max neighbour − 1))} over the cell and its ring-1 neighbours, so
 *       walking 300 m out of a hotspot does not dodge the surge.</li>
 * </ol>
 */
public record SurgeModel(double sensitivity, double threshold, int minDemand, double alpha, double spill, double max) {

    public SurgeModel {
        if (sensitivity <= 0 || threshold < 0 || minDemand < 1 || alpha <= 0 || alpha > 1 || spill < 0 || spill > 1 || max < 1) {
            throw new IllegalArgumentException("invalid surge parameters");
        }
    }

    /** Result of a step: the new smoothed state (only surging cells) and the multipliers to publish (> 1.00 only). */
    public record Step(Map<String, Double> smoothed, Map<String, BigDecimal> effective) {
    }

    public double raw(long demand, long supply) {
        if (demand < minDemand) {
            return 1.0;
        }
        double ratio = (double) demand / Math.max(supply, 1);
        return Math.clamp(1 + sensitivity * (ratio - threshold), 1.0, max);
    }

    /**
     * @param demand     requests per cell in the window
     * @param supply     available drivers per cell (latest sample)
     * @param previous   smoothed multipliers from the previous step
     * @param neighbours the cell and its ring-1 neighbours
     * @param supplyKnown false when no fresh supply sample exists: then surge can only decay, never rise (missing
     *                   supply data must never look like zero supply)
     */
    public Step step(Map<String, Long> demand, Map<String, Long> supply, Map<String, Double> previous,
            Function<String, List<String>> neighbours, boolean supplyKnown) {
        Set<String> cells = new HashSet<>(previous.keySet());
        if (supplyKnown) {
            cells.addAll(demand.keySet());
        }
        Map<String, Double> smoothed = new HashMap<>();
        for (String cell : cells) {
            double raw = supplyKnown ? raw(demand.getOrDefault(cell, 0L), supply.getOrDefault(cell, 0L)) : 1.0;
            double next = alpha * raw + (1 - alpha) * previous.getOrDefault(cell, 1.0);
            if (next >= 1.01) {
                smoothed.put(cell, next);
            }
        }
        Map<String, Double> effective = new HashMap<>();
        smoothed.forEach((cell, own) -> {
            for (String target : neighbours.apply(cell)) {
                double contribution = target.equals(cell) ? own : 1 + spill * (own - 1);
                effective.merge(target, contribution, Math::max);
            }
        });
        Map<String, BigDecimal> published = new HashMap<>();
        effective.forEach((cell, value) -> {
            BigDecimal rounded = BigDecimal.valueOf(Math.min(value, max)).setScale(2, RoundingMode.HALF_UP);
            if (rounded.compareTo(BigDecimal.ONE) > 0) {
                published.put(cell, rounded);
            }
        });
        return new Step(Map.copyOf(smoothed), Map.copyOf(published));
    }
}
