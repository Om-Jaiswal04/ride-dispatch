package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.test.ContainerImages;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** V4 makes the rate card mandatory: existing trips must get the rates that were in effect, per vehicle type. */
@Testcontainers(disabledWithoutDocker = true)
class V4MigrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(ContainerImages.POSTGRES);

    private static Flyway flyway(String target) {
        return Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").target(target).load();
    }

    @Test
    void backfillsTheRateCardsThatWereInEffect() throws SQLException {
        flyway("3").migrate();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement s = c.createStatement()) {
            for (String type : new String[] {"ECONOMY", "PREMIUM", "XL"}) {
                s.execute("""
                        INSERT INTO trips (id, rider_id, city_id, vehicle_type, status, pickup_lat, pickup_lng, dropoff_lat,
                                           dropoff_lng, currency, estimated_fare, surge_multiplier, requested_at, updated_at)
                        VALUES (gen_random_uuid(), gen_random_uuid(), 'blr', '%s', 'NO_DRIVER_FOUND', 12.97, 77.60, 12.93, 77.63,
                                'INR', 150.00, 1.00, now(), now())""".formatted(type));
            }

            flyway("4").migrate();

            try (ResultSet rs = s.executeQuery("SELECT vehicle_type, fare_base, fare_per_km, fare_minimum, road_factor, quote_id, "
                    + "pickup_h3 FROM trips ORDER BY fare_base")) {
                String[][] expected = {{"ECONOMY", "40.00", "12.00", "60.00"}, {"PREMIUM", "80.00", "20.00", "120.00"},
                        {"XL", "100.00", "25.00", "150.00"}};
                for (String[] e : expected) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo(e[0]);
                    assertThat(rs.getBigDecimal(2)).isEqualByComparingTo(e[1]);
                    assertThat(rs.getBigDecimal(3)).isEqualByComparingTo(e[2]);
                    assertThat(rs.getBigDecimal(4)).isEqualByComparingTo(e[3]);
                    assertThat(rs.getBigDecimal(5)).isEqualByComparingTo("1.35");
                    assertThat(rs.getObject(6)).as("pre-quote trips have no quote").isNull();
                    assertThat(rs.getObject(7)).isNull();
                }
            }
            assertThatThrownBy(() -> s.execute("UPDATE trips SET quote_id = gen_random_uuid() WHERE vehicle_type = 'XL'"))
                    .hasMessageContaining("ck_trips_quote_with_cell");
            s.execute("UPDATE trips SET quote_id = '00000000-0000-7000-8000-000000000001', pickup_h3 = '8861892593fffff' "
                    + "WHERE vehicle_type = 'XL'");
            assertThatThrownBy(() -> s.execute("UPDATE trips SET quote_id = '00000000-0000-7000-8000-000000000001', "
                    + "pickup_h3 = '8861892593fffff' WHERE vehicle_type = 'PREMIUM'")).hasMessageContaining("ux_trips_quote");
        }
    }
}
