package com.ridedispatch.common.domain;

import static org.assertj.core.api.Assertions.assertThat;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

class GeoPointPropertiesTest {

    private static final double MAX_DISTANCE = Math.PI * GeoPoint.EARTH_MEAN_RADIUS_METERS;
    private static final double EPSILON_METERS = 1e-3;

    @Property
    void distanceIsSymmetric(@ForAll("points") GeoPoint a, @ForAll("points") GeoPoint b) {
        assertThat(a.distanceMetersTo(b)).isCloseTo(b.distanceMetersTo(a), org.assertj.core.api.Assertions.within(EPSILON_METERS));
    }

    @Property
    void distanceIsBoundedAndFinite(@ForAll("points") GeoPoint a, @ForAll("points") GeoPoint b) {
        double d = a.distanceMetersTo(b);
        assertThat(d).isFinite().isGreaterThanOrEqualTo(0.0).isLessThanOrEqualTo(MAX_DISTANCE + EPSILON_METERS);
    }

    @Property
    void satisfiesTriangleInequality(
            @ForAll("points") GeoPoint a, @ForAll("points") GeoPoint b, @ForAll("points") GeoPoint c) {
        assertThat(a.distanceMetersTo(c))
                .isLessThanOrEqualTo(a.distanceMetersTo(b) + b.distanceMetersTo(c) + EPSILON_METERS);
    }

    @Provide
    Arbitrary<GeoPoint> points() {
        return Combinators.combine(
                        Arbitraries.doubles().between(-90, 90),
                        Arbitraries.doubles().between(-180, 180))
                .as(GeoPoint::new);
    }
}
