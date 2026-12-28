package com.ridedispatch.simulator;

/** A simulated rider, derived from its index (accounts are reused across runs). Phones never collide with drivers'. */
record RiderAccount(int index, String email, String phone) {

    static RiderAccount of(int index) {
        if (index < 0 || index > 999_999_999) {
            throw new IllegalArgumentException("index out of range");
        }
        return new RiderAccount(index, "sim-rider-" + index + "@sim.ride-dispatch.test", "+917" + String.format("%09d", index));
    }
}
