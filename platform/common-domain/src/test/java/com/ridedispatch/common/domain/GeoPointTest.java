package com.ridedispatch.common.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GeoPointTest {

    /** One degree of arc on a sphere of the mean Earth radius: R * PI / 180. */
    private static final double ONE_DEGREE_METERS = GeoPoint.EARTH_MEAN_RADIUS_METERS * Math.PI / 180.0;

    @ParameterizedTest
    @CsvSource({"90.0001, 0", "-90.0001, 0", "0, 180.0001", "0, -180.0001", "NaN, 0", "0, NaN", "Infinity, 0", "0, -Infinity"})
    void rejectsInvalidCoordinates(double lat, double lng) {
        assertThatIllegalArgumentException().isThrownBy(() -> GeoPoint.of(lat, lng));
    }

    @ParameterizedTest
    @CsvSource({"90, 180", "-90, -180", "0, 0"})
    void acceptsBoundaryCoordinates(double lat, double lng) {
        assertThat(GeoPoint.of(lat, lng)).isEqualTo(new GeoPoint(lat, lng));
    }

    @Test
    void distanceToSelfIsZero() {
        GeoPoint p = GeoPoint.of(12.9716, 77.5946);
        assertThat(p.distanceMetersTo(p)).isZero();
    }

    @Test
    void oneDegreeAlongTheEquator() {
        assertThat(GeoPoint.of(0, 0).distanceMetersTo(GeoPoint.of(0, 1)))
                .isCloseTo(ONE_DEGREE_METERS, within(1e-6));
        assertThat(ONE_DEGREE_METERS).isCloseTo(111_195.08, within(0.01));
    }

    @Test
    void oneDegreeAlongAMeridian() {
        assertThat(GeoPoint.of(10, 20).distanceMetersTo(GeoPoint.of(11, 20)))
                .isCloseTo(ONE_DEGREE_METERS, within(1e-6));
    }

    @Test
    void wrapsAcrossTheAntimeridian() {
        assertThat(GeoPoint.of(0, 179.5).distanceMetersTo(GeoPoint.of(0, -179.5)))
                .isCloseTo(ONE_DEGREE_METERS, within(1e-6));
        assertThat(GeoPoint.of(0, 180).distanceMetersTo(GeoPoint.of(0, -180))).isCloseTo(0.0, within(1e-6));
    }

    @Test
    void poleToPoleIsHalfACircumference() {
        assertThat(GeoPoint.of(90, 0).distanceMetersTo(GeoPoint.of(-90, 0)))
                .isCloseTo(Math.PI * GeoPoint.EARTH_MEAN_RADIUS_METERS, within(1e-6));
    }

    @Test
    void antipodalPointsDoNotProduceNaN() {
        double d = GeoPoint.of(45, 30).distanceMetersTo(GeoPoint.of(-45, -150));
        assertThat(d).isCloseTo(Math.PI * GeoPoint.EARTH_MEAN_RADIUS_METERS, within(1e-3));
    }
}
