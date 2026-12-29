package com.ridedispatch.mockpsp;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

/**
 * The provider's books. Every mutating operation carries an idempotency key: the first request with a key is executed
 * and its response stored; later requests with the same key and the same parameters get the stored response without
 * executing again; the same key with different parameters is refused. Thread-safe (one lock; it is a test double).
 *
 * <p>Card rules modelled: one capture per authorization, never above the authorized amount; a captured
 * authorization cannot be voided; a voided one cannot be captured.
 */
public final class PspLedger {

    /** What happened to a request, before HTTP. {@code delayMs} is added before responding (timeout-after-success). */
    public record Result(int status, Map<String, Object> body, long delayMs, boolean executed) {
    }

    /** One planned fault, consumed by the next mutating request (deterministic tests). */
    public enum Scripted { OK, ERROR_BEFORE, TIMEOUT_AFTER_SUCCESS, DECLINE }

    public enum AuthStatus { AUTHORIZED, CAPTURED, VOIDED }

    /** An authorization and what happened to it — the view a reconciliation checker compares against. */
    public record Authorization(String id, String customer, String reference, BigDecimal amount, String currency,
            AuthStatus status, BigDecimal captured, int captureExecutions) {
    }

    private record Stored(String operation, String fingerprint, int status, Map<String, Object> body) {
    }

    private final Map<String, Stored> byKey = new HashMap<>();
    private final Map<String, Authorization> authorizations = new LinkedHashMap<>();
    private final Deque<Scripted> script = new ArrayDeque<>();
    private Faults faults = Faults.NONE;
    private Random random;
    private int declined;

    public PspLedger(long seed) {
        this.random = new Random(seed);
    }

    public synchronized void setFaults(Faults faults) {
        this.faults = faults;
    }

    public synchronized Faults faults() {
        return faults;
    }

    public synchronized void script(List<Scripted> next) {
        script.addAll(next);
    }

    public synchronized void reset(long seed) {
        byKey.clear();
        authorizations.clear();
        script.clear();
        faults = Faults.NONE;
        random = new Random(seed);
        declined = 0;
    }

    // ------------------------------------------------------------------ operations

    public synchronized Result authorize(String key, String customer, String reference, BigDecimal amount, String currency) {
        String fingerprint = "authorize|" + customer + "|" + reference + "|" + amount.stripTrailingZeros().toPlainString() + "|" + currency;
        return idempotent(key, "authorize", fingerprint, fault -> {
            if (amount.signum() <= 0 || !currency.matches("[A-Z]{3}")) {
                return new Result(400, Map.of("error", "invalid_request"), 0, false);
            }
            if (fault == Scripted.DECLINE || declines(customer)) {
                declined++;
                return new Result(402, Map.of("status", "DECLINED", "code", "insufficient_funds"), 0, true);
            }
            String id = "auth_" + UUID.randomUUID().toString().replace("-", "");
            authorizations.put(id, new Authorization(id, customer, reference, amount, currency, AuthStatus.AUTHORIZED, BigDecimal.ZERO, 0));
            return new Result(201, Map.of("status", "AUTHORIZED", "authorizationId", id, "amount", amount.toPlainString(),
                    "currency", currency), 0, true);
        });
    }

    public synchronized Result capture(String key, String authorizationId, BigDecimal amount) {
        String fingerprint = "capture|" + authorizationId + "|" + amount.stripTrailingZeros().toPlainString();
        return idempotent(key, "capture", fingerprint, fault -> {
            Authorization auth = authorizations.get(authorizationId);
            if (auth == null) {
                return new Result(404, Map.of("error", "no_such_authorization"), 0, false);
            }
            if (auth.status() != AuthStatus.AUTHORIZED) {
                return new Result(409, Map.of("error", auth.status() == AuthStatus.CAPTURED ? "already_captured" : "authorization_voided"), 0, false);
            }
            if (amount.signum() <= 0 || amount.compareTo(auth.amount()) > 0) {
                return new Result(422, Map.of("error", "amount_exceeds_authorization"), 0, false);
            }
            String captureId = "cap_" + UUID.randomUUID().toString().replace("-", "");
            authorizations.put(authorizationId, new Authorization(auth.id(), auth.customer(), auth.reference(), auth.amount(),
                    auth.currency(), AuthStatus.CAPTURED, amount, auth.captureExecutions() + 1));
            return new Result(200, Map.of("status", "CAPTURED", "captureId", captureId, "amount", amount.toPlainString()), 0, true);
        });
    }

    public synchronized Result voidAuthorization(String key, String authorizationId) {
        return idempotent(key, "void", "void|" + authorizationId, fault -> {
            Authorization auth = authorizations.get(authorizationId);
            if (auth == null) {
                return new Result(404, Map.of("error", "no_such_authorization"), 0, false);
            }
            if (auth.status() == AuthStatus.CAPTURED) {
                return new Result(409, Map.of("error", "already_captured"), 0, false);
            }
            authorizations.put(authorizationId, new Authorization(auth.id(), auth.customer(), auth.reference(), auth.amount(),
                    auth.currency(), AuthStatus.VOIDED, BigDecimal.ZERO, auth.captureExecutions()));
            return new Result(200, Map.of("status", "VOIDED"), 0, true);
        });
    }

    /** The stored outcome of an operation by its idempotency key (reconciliation). */
    public synchronized Optional<Map<String, Object>> lookup(String key) {
        Stored stored = byKey.get(key);
        if (stored == null) {
            return Optional.empty();
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("operation", stored.operation());
        view.put("httpStatus", stored.status());
        view.put("body", stored.body());
        return Optional.of(view);
    }

    public synchronized List<Authorization> authorizations() {
        return List.copyOf(new ArrayList<>(authorizations.values()));
    }

    public synchronized int declinedCount() {
        return declined;
    }

    // ------------------------------------------------------------------ internals

    private interface Operation {
        Result run(Scripted fault);
    }

    private Result idempotent(String key, String operation, String fingerprint, Operation op) {
        if (key == null || key.isBlank() || key.length() > 255) {
            return new Result(400, Map.of("error", "idempotency_key_required"), 0, false);
        }
        Stored stored = byKey.get(key);
        if (stored != null) {
            if (!stored.fingerprint().equals(fingerprint)) {
                return new Result(422, Map.of("error", "idempotency_key_reused"), 0, false);
            }
            Map<String, Object> replay = new LinkedHashMap<>(stored.body());
            replay.put("replayed", true);
            return new Result(stored.status(), replay, 0, false);
        }
        Scripted fault = nextFault();
        if (fault == Scripted.ERROR_BEFORE) {
            return new Result(503, Map.of("error", "temporarily_unavailable"), 0, false);
        }
        Result result = op.run(fault);
        if (result.executed()) {   // only outcomes that changed (or decided) something are remembered
            byKey.put(key, new Stored(operation, fingerprint, result.status(), result.body()));
        }
        long delay = fault == Scripted.TIMEOUT_AFTER_SUCCESS ? faults.hangMs() : 0;
        return new Result(result.status(), result.body(), delay, result.executed());
    }

    private Scripted nextFault() {
        if (!script.isEmpty()) {
            return script.poll();
        }
        double r = random.nextDouble();
        if (r < faults.errorRate()) {
            return Scripted.ERROR_BEFORE;
        }
        if (r < faults.errorRate() + faults.timeoutAfterSuccessRate()) {
            return Scripted.TIMEOUT_AFTER_SUCCESS;
        }
        return Scripted.OK;
    }

    private boolean declines(String customer) {
        if (faults.declineRate() <= 0) {
            return false;
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(customer.getBytes(StandardCharsets.UTF_8));
            long bucket = ((h[0] & 0xffL) << 8 | (h[1] & 0xffL)) % 10_000;
            return bucket < faults.declineRate() * 10_000;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
