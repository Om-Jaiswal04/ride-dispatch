package com.ridedispatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import com.ridedispatch.pricing.domain.SurgeModel;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class SurgeModelTest {

    private static final SurgeModel MODEL = new SurgeModel(0.5, 1.0, 3, 0.5, 0.5, 3.0);
    /** A toy grid: A's neighbours are B and C. */
    private static final Function<String, List<String>> DISK = cell -> switch (cell) {
        case "A" -> List.of("A", "B", "C");
        case "B" -> List.of("B", "A");
        default -> List.of(cell);
    };

    @Test
    void rawFollowsTheDemandToSupplyRatioWithinBounds() {
        assertThat(MODEL.raw(2, 0)).as("below min demand").isEqualTo(1.0);
        assertThat(MODEL.raw(10, 10)).as("ratio at threshold").isEqualTo(1.0);
        assertThat(MODEL.raw(20, 10)).as("1 + 0.5 x (2 - 1)").isEqualTo(1.5);
        assertThat(MODEL.raw(30, 5)).as("1 + 0.5 x (6 - 1) = 3.5 -> capped").isEqualTo(3.0);
        assertThat(MODEL.raw(4, 0)).as("no drivers counts as one").isEqualTo(2.5);
    }

    @Test
    void surgeRisesGraduallyAndSpillsToNeighboursAtHalfStrength() {
        SurgeModel.Step first = MODEL.step(Map.of("A", 20L), Map.of("A", 10L), Map.of(), DISK, true);
        assertThat(first.smoothed().get("A")).isCloseTo(1.25, within(1e-9));   // halfway to 1.5
        assertThat(first.effective()).containsEntry("A", new BigDecimal("1.25"))
                .containsEntry("B", new BigDecimal("1.13"))                      // 1 + 0.5 x 0.25 = 1.125 -> HALF_UP
                .containsEntry("C", new BigDecimal("1.13"));
        SurgeModel.Step second = MODEL.step(Map.of("A", 20L), Map.of("A", 10L), first.smoothed(), DISK, true);
        assertThat(second.smoothed().get("A")).isCloseTo(1.375, within(1e-9));
    }

    @Test
    void aCellKeepsTheHigherOfItsOwnAndItsNeighboursSpill() {
        SurgeModel.Step step = MODEL.step(Map.of(), Map.of(), Map.of("A", 3.0, "B", 1.2), DISK, true);
        // B's own decays to 1.1, A's spill into B is 1 + 0.5 x (2.0 - 1) = 1.5
        assertThat(step.effective().get("B")).isEqualByComparingTo("1.50");
    }

    @Test
    void withoutDemandSurgeDecaysToNothing() {
        Map<String, Double> state = Map.of("A", 2.0);
        int steps = 0;
        while (!state.isEmpty()) {
            state = MODEL.step(Map.of(), Map.of("A", 10L), state, DISK, true).smoothed();
            steps++;
        }
        assertThat(steps).as("halves the excess each step: 1 -> 0.5 -> ... < 0.01").isEqualTo(7);
        assertThat(MODEL.step(Map.of(), Map.of(), Map.of(), DISK, true).effective()).isEmpty();
    }

    @Test
    void unknownSupplyNeverRaisesSurgeButLetsItDecay() {
        assertThat(MODEL.step(Map.of("A", 50L), Map.of(), Map.of(), DISK, false).effective()).isEmpty();
        assertThat(MODEL.step(Map.of("A", 50L), Map.of(), Map.of("A", 2.0), DISK, false).smoothed().get("A"))
                .isCloseTo(1.5, within(1e-9));
    }

    @Test
    void parametersAreValidated() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SurgeModel(0, 1, 3, 0.5, 0.5, 3));
        assertThatIllegalArgumentException().isThrownBy(() -> new SurgeModel(0.5, 1, 3, 1.5, 0.5, 3));
        assertThatIllegalArgumentException().isThrownBy(() -> new SurgeModel(0.5, 1, 3, 0.5, 0.5, 0.9));
    }
}
