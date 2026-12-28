package com.ridedispatch.pricing.adapter.out.redis;

/** {@code surge:{city}:<h3 cell>} → multiplier with two decimals; absent = 1.00 (docs/PLAN.md §5.3). */
final class SurgeKeys {

    private SurgeKeys() {
    }

    static String surge(String city, String cell) {
        return "surge:{" + city + "}:" + cell;
    }
}
