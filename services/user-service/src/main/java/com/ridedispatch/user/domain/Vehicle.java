package com.ridedispatch.user.domain;

import com.ridedispatch.common.domain.VehicleType;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A driver's vehicle. The type decides which rides the driver is offered, so it is set by the platform at onboarding
 * and carried in the driver's token — never taken from the driver's app at go-online time.
 *
 * @param plate normalized: upper case, no spaces or dashes ({@code "KA 01-AB 1234"} → {@code "KA01AB1234"})
 */
public record Vehicle(VehicleType type, String plate) {

    private static final Pattern PLATE = Pattern.compile("[A-Z0-9]{4,12}");

    public Vehicle {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(plate, "plate");
        plate = plate.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (!PLATE.matcher(plate).matches()) {
            throw new IllegalArgumentException("plate must be 4-12 letters or digits");
        }
    }
}
