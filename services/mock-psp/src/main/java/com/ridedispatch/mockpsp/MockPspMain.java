package com.ridedispatch.mockpsp;

import java.io.IOException;

/**
 * Runs the mock provider: {@code PORT} (default 8088), {@code MOCK_PSP_API_KEY} (default {@code sk_local_mock}),
 * {@code MOCK_PSP_SEED} (default 42), {@code MOCK_PSP_BIND} (default 127.0.0.1: local only; a container sets
 * 0.0.0.0 and relies on its network policy instead). Faults are set at runtime via {@code PUT /admin/faults}.
 */
public final class MockPspMain {

    private MockPspMain() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = Integer.parseInt(env("PORT", "8088"));
        String apiKey = env("MOCK_PSP_API_KEY", "sk_local_mock");
        long seed = Long.parseLong(env("MOCK_PSP_SEED", "42"));
        String bind = env("MOCK_PSP_BIND", "127.0.0.1");
        PspHttpServer server = new PspHttpServer(new PspLedger(seed), apiKey, bind, port).start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        System.out.println("mock-psp listening on " + server.baseUrl());
        Thread.currentThread().join();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
