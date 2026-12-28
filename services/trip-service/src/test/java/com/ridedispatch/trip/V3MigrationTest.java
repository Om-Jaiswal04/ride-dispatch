package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.test.ContainerImages;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V3 adds constraints that existing rows must already satisfy, so it backfills first. This runs it against a
 * database holding Phase 3 data in every status — the case an empty test database never exercises.
 */
@Testcontainers(disabledWithoutDocker = true)
class V3MigrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(ContainerImages.POSTGRES);

    private static Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    @Test
    void backfillsLiveRowsSoTheNewConstraintsHold() throws SQLException {
        flyway("2").migrate();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement s = c.createStatement()) {
            String[][] rows = {
                    {"00000000-0000-7000-8000-000000000001", "SEARCHING", "NULL", "NULL", "NULL"},
                    {"00000000-0000-7000-8000-000000000002", "DRIVER_ASSIGNED", "gen_random_uuid()", "NULL", "NULL"},
                    {"00000000-0000-7000-8000-000000000003", "DRIVER_ARRIVED", "gen_random_uuid()", "NULL", "NULL"},
                    {"00000000-0000-7000-8000-000000000004", "IN_PROGRESS", "gen_random_uuid()", "NULL", "NULL"},
                    {"00000000-0000-7000-8000-000000000005", "COMPLETED", "gen_random_uuid()", "150.00", "NULL"},
                    {"00000000-0000-7000-8000-000000000006", "CANCELLED", "gen_random_uuid()", "NULL", "'RIDER'"},
                    {"00000000-0000-7000-8000-000000000007", "NO_DRIVER_FOUND", "NULL", "NULL", "NULL"},
            };
            for (String[] r : rows) {
                s.execute("""
                        INSERT INTO trips (id, rider_id, driver_id, city_id, vehicle_type, status, pickup_lat, pickup_lng,
                                           dropoff_lat, dropoff_lng, currency, estimated_fare, surge_multiplier, final_fare,
                                           requested_at, cancelled_by, updated_at)
                        VALUES ('%s', gen_random_uuid(), %s, 'blr', 'ECONOMY', '%s', 12.97, 77.60, 12.93, 77.63,
                                'INR', 150.00, 1.00, %s, now(), %s, now())""".formatted(r[0], r[2], r[1], r[3], r[4]));
            }

            flyway("3").migrate();

            Map<String, String[]> after = new HashMap<>();
            try (ResultSet rs = s.executeQuery("SELECT status, start_code, start_code_failures, end_lat, end_lng, cancellation_fee FROM trips")) {
                while (rs.next()) {
                    after.put(rs.getString(1), new String[] {rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)});
                }
            }
            assertThat(after).hasSize(7);
            assertThat(after.get("DRIVER_ASSIGNED")[0]).matches("[0-9]{4}");
            assertThat(after.get("DRIVER_ARRIVED")[0]).matches("[0-9]{4}");
            for (String status : new String[] {"SEARCHING", "IN_PROGRESS", "COMPLETED", "CANCELLED", "NO_DRIVER_FOUND"}) {
                assertThat(after.get(status)[0]).as(status).isNull();
            }
            after.values().forEach(v -> assertThat(v[1]).isEqualTo("0"));
            assertThat(after.get("COMPLETED")[2]).isEqualTo("12.93");
            assertThat(after.get("COMPLETED")[3]).isEqualTo("77.63");
            assertThat(after.get("IN_PROGRESS")[2]).isNull();
            assertThat(after.get("CANCELLED")[4]).as("no retroactive fees").isNull();

            assertThatThrownBy(() -> s.execute("UPDATE trips SET start_code = '1234' WHERE status = 'IN_PROGRESS'"))
                    .hasMessageContaining("ck_trips_start_code_while_waiting");
            assertThatThrownBy(() -> s.execute("UPDATE trips SET cancellation_fee = 50 WHERE status = 'SEARCHING'"))
                    .hasMessageContaining("ck_trips_fee_only_rider_cancel");
            assertThatThrownBy(() -> s.execute("UPDATE trips SET start_code_failures = 6 WHERE status = 'DRIVER_ARRIVED'"))
                    .hasMessageContaining("start_code_failures");
        }
    }
}
