package com.ridedispatch.mockpsp;

import java.io.IOException;

/**
 * Runs the mock provider: {@code PORT} (default 8088), {@code MOCK_PSP_API_KEY} (default {@code sk_local_mock}),
 * {@code MOCK_PSP_SEED} (default 42). Binds to 127.0.0.1 only. Faults are set at runtime via {@code PUT /admin/faults}.
 */
public final class MockPspMain {

    private MockPspMain() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = Integer.parseInt(env("PORT", "8088"));
        String apiKey = env("MOCK_PSP_API_KEY", "sk_local_mock");
        long seed = Long.parseLong(env("MOCK_PSP_SEED", "42"));
        PspHttpServer server = new PspHttpServer(new PspLedger(seed), apiKey, "127.0.0.1", port).start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        System.out.println("mock-psp listening on " + server.baseUrl());
        Thread.currentThread().join();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
