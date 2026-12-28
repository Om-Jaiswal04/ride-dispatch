package com.ridedispatch.common.jwt.test;

import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Serves a JWKS at {@code /.well-known/jwks.json} on an ephemeral localhost port, so services under test fetch
 * keys over HTTP exactly as in production (no mocked decoder).
 */
public final class JwksTestServer implements AutoCloseable {

    public static final String PATH = "/.well-known/jwks.json";

    private final HttpServer server;
    private final AtomicReference<JWKSet> jwks;
    private final AtomicInteger requests = new AtomicInteger();

    public JwksTestServer(JWKSet jwks) {
        this.jwks = new AtomicReference<>(jwks);
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext(PATH, exchange -> {
            requests.incrementAndGet();
            byte[] body = this.jwks.get().toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());   // concurrent requests, like a real server
        server.start();
    }

    public static JwksTestServer serving(TestJwtIssuer issuer) {
        return new JwksTestServer(issuer.publicJwks());
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + PATH);
    }

    /** Replace the served keys, e.g. to simulate key rotation. */
    public void serve(JWKSet newJwks) {
        jwks.set(newJwks);
    }

    public int requestCount() {
        return requests.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
