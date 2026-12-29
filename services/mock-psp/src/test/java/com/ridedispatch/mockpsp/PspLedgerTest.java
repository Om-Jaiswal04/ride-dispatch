package com.ridedispatch.mockpsp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PspLedgerTest {

    private final PspLedger ledger = new PspLedger(1);

    private String authorize(String key) {
        PspLedger.Result r = ledger.authorize(key, "rider-1", "trip-1", new BigDecimal("180.00"), "INR");
        assertThat(r.status()).isEqualTo(201);
        return (String) r.body().get("authorizationId");
    }

    @Test
    void sameKeySameRequestReplaysWithoutExecutingAgain() {
        String id = authorize("trip-1:AUTHORIZE");
        PspLedger.Result replay = ledger.authorize("trip-1:AUTHORIZE", "rider-1", "trip-1", new BigDecimal("180.0"), "INR");
        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.body()).containsEntry("authorizationId", id).containsEntry("replayed", true);
        assertThat(ledger.authorizations()).hasSize(1);

        PspLedger.Result mismatch = ledger.authorize("trip-1:AUTHORIZE", "rider-1", "trip-1", new BigDecimal("999.00"), "INR");
        assertThat(mismatch.status()).as("same key, different request").isEqualTo(422);
    }

    @Test
    void oneCaptureNeverAboveTheAuthorizationAndReplaysAreFree() {
        String id = authorize("a");
        assertThat(ledger.capture("c1", id, new BigDecimal("200.00")).status()).as("above authorized").isEqualTo(422);
        assertThat(ledger.capture("c1", id, new BigDecimal("150.00")).status()).isEqualTo(200);
        assertThat(ledger.capture("c1", id, new BigDecimal("150.00")).body()).containsEntry("replayed", true);
        assertThat(ledger.capture("c2", id, new BigDecimal("10.00")).status()).as("second capture, new key").isEqualTo(409);
        assertThat(ledger.voidAuthorization("v1", id).status()).as("captured cannot be voided").isEqualTo(409);

        PspLedger.Authorization auth = ledger.authorizations().getFirst();
        assertThat(auth.status()).isEqualTo(PspLedger.AuthStatus.CAPTURED);
        assertThat(auth.captured()).isEqualByComparingTo("150.00");
        assertThat(auth.captureExecutions()).isEqualTo(1);
    }

    @Test
    void voidedAuthorizationsCannotBeCaptured() {
        String id = authorize("a");
        assertThat(ledger.voidAuthorization("v", id).status()).isEqualTo(200);
        assertThat(ledger.capture("c", id, BigDecimal.ONE).status()).isEqualTo(409);
    }

    @Test
    void errorsBeforeProcessingAreNotRememberedSoARetryExecutes() {
        ledger.script(List.of(PspLedger.Scripted.ERROR_BEFORE));
        assertThat(ledger.authorize("k", "r", "t", BigDecimal.TEN, "INR").status()).isEqualTo(503);
        assertThat(ledger.lookup("k")).isEmpty();
        assertThat(ledger.authorize("k", "r", "t", BigDecimal.TEN, "INR").status()).isEqualTo(201);
    }

    @Test
    void timeoutAfterSuccessRecordsTheOutcomeAndDelaysTheAnswer() {
        ledger.setFaults(new Faults(0, 0, 0, 0, 5_000));
        ledger.script(List.of(PspLedger.Scripted.TIMEOUT_AFTER_SUCCESS));
        PspLedger.Result r = ledger.authorize("k", "r", "t", BigDecimal.TEN, "INR");
        assertThat(r.delayMs()).isEqualTo(5_000);
        assertThat(ledger.lookup("k")).hasValueSatisfying(op -> assertThat(op).containsEntry("httpStatus", 201));
        assertThat(ledger.authorize("k", "r", "t", BigDecimal.TEN, "INR").delayMs()).as("the replay is prompt").isZero();
    }

    @Test
    void declinesAreDecidedPerCustomerAndRemembered() {
        ledger.setFaults(new Faults(0, 0, 0, 0.5, 0));
        int declined = 0;
        for (int i = 0; i < 1_000; i++) {
            int first = ledger.authorize("k" + i, "customer-" + i, "t" + i, BigDecimal.TEN, "INR").status();
            int again = ledger.authorize("k" + i + "-b", "customer-" + i, "t" + i + "b", BigDecimal.TEN, "INR").status();
            assertThat(again).as("consistent per customer").isEqualTo(first);
            if (first == 402) {
                declined++;
            }
        }
        assertThat(declined).isBetween(430, 570);
        assertThat(ledger.lookup("k0")).isPresent();   // a decline is an outcome: a retry must not "try again"
    }
}
