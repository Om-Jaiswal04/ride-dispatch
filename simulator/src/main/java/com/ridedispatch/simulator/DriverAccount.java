package com.ridedispatch.simulator;

/**
 * A simulated driver's account, derived deterministically from its index so every run reuses the same accounts
 * (signup returns 409 for existing ones; login still works).
 */
record DriverAccount(int index, String email, String phone, String plate, String vehicleType) {

    private static final String[] MIX = {"ECONOMY", "ECONOMY", "ECONOMY", "ECONOMY", "ECONOMY", "ECONOMY", "ECONOMY",
            "PREMIUM", "PREMIUM", "XL"};   // 70 / 20 / 10

    static DriverAccount of(int index) {
        if (index < 0 || index > 999_999_999) {
            throw new IllegalArgumentException("index out of range");
        }
        return new DriverAccount(index,
                "sim-driver-" + index + "@sim.ride-dispatch.test",
                "+916" + String.format("%09d", index),
                "SIM" + String.format("%07d", index),
                MIX[index % MIX.length]);
    }
}
