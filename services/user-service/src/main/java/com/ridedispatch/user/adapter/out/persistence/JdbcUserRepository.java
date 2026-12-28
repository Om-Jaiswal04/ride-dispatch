package com.ridedispatch.user.adapter.out.persistence;

import com.ridedispatch.common.domain.Role;
import com.ridedispatch.user.application.DuplicateUserException;
import com.ridedispatch.user.application.UserRepository;
import com.ridedispatch.user.domain.Email;
import com.ridedispatch.user.domain.PhoneNumber;
import com.ridedispatch.user.domain.User;
import com.ridedispatch.user.domain.Vehicle;
import com.ridedispatch.common.domain.VehicleType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcUserRepository implements UserRepository {

    private static final String COLUMNS = "id, role, name, email, phone, password_hash, created_at";
    private static final String SELECT = "SELECT u.id, u.role, u.name, u.email, u.phone, u.password_hash, u.created_at, "
            + "v.type AS vehicle_type, v.plate AS vehicle_plate FROM users u LEFT JOIN vehicles v ON v.driver_id = u.id ";

    private final JdbcClient jdbc;

    JdbcUserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(User user) {
        try {
            jdbc.sql("INSERT INTO users (" + COLUMNS + ") VALUES (:id, :role, :name, :email, :phone, :passwordHash, :createdAt)")
                    .param("id", user.id())
                    .param("role", user.role().name())
                    .param("name", user.name())
                    .param("email", user.email().value())
                    .param("phone", user.phone().value())
                    .param("passwordHash", user.passwordHash())
                    .param("createdAt", OffsetDateTime.ofInstant(user.createdAt(), ZoneOffset.UTC))
                    .update();
            Vehicle vehicle = user.vehicle();
            if (vehicle != null) {
                jdbc.sql("INSERT INTO vehicles (driver_id, type, plate, created_at) VALUES (:driverId, :type, :plate, :createdAt)")
                        .param("driverId", user.id())
                        .param("type", vehicle.type().name())
                        .param("plate", vehicle.plate())
                        .param("createdAt", OffsetDateTime.ofInstant(user.createdAt(), ZoneOffset.UTC))
                        .update();
            }
        } catch (DuplicateKeyException e) {
            String constraint = PostgresErrors.constraintName(e);
            if ("ux_users_email".equals(constraint)) {
                throw new DuplicateUserException(DuplicateUserException.Field.EMAIL, e);
            }
            if ("ux_users_phone".equals(constraint)) {
                throw new DuplicateUserException(DuplicateUserException.Field.PHONE, e);
            }
            if ("ux_vehicles_plate".equals(constraint)) {
                throw new DuplicateUserException(DuplicateUserException.Field.PLATE, e);
            }
            throw e;
        }
    }

    @Override
    public Optional<User> findById(UUID id) {
        return jdbc.sql(SELECT + "WHERE u.id = :id").param("id", id).query(JdbcUserRepository::map).optional();
    }

    @Override
    public Optional<User> findByEmail(Email email) {
        return jdbc.sql(SELECT + "WHERE u.email = :email")
                .param("email", email.value()).query(JdbcUserRepository::map).optional();
    }

    private static User map(ResultSet rs, int row) throws SQLException {
        String vehicleType = rs.getString("vehicle_type");
        return new User(
                rs.getObject("id", UUID.class),
                Role.valueOf(rs.getString("role")),
                rs.getString("name"),
                new Email(rs.getString("email")),
                new PhoneNumber(rs.getString("phone")),
                rs.getString("password_hash"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                vehicleType == null ? null : new Vehicle(VehicleType.valueOf(vehicleType), rs.getString("vehicle_plate")));
    }
}
