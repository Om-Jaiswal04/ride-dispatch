package com.ridedispatch.payment.application;

import com.ridedispatch.mockpsp.PspLedger;
import com.ridedispatch.payment.domain.PspResponse;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;

/**
 * The mock provider's real ledger, called in-process. A result the provider would answer late
 * ({@code delayMs > 0}: timeout after success) is reported to the caller as Unknown — what a client with a timeout sees.
 */
final class LedgerPspClient implements PspClient {

    private final PspLedger ledger;

    LedgerPspClient(PspLedger ledger) {
        this.ledger = ledger;
    }

    @Override
    public PspResponse authorize(String key, UUID customer, UUID reference, BigDecimal amount, Currency currency) {
        return answer(ledger.authorize(key, customer.toString(), reference.toString(), amount, currency.getCurrencyCode()));
    }

    @Override
    public PspResponse capture(String key, String authorizationId, BigDecimal amount) {
        return answer(ledger.capture(key, authorizationId, amount));
    }

    @Override
    public PspResponse voidAuthorization(String key, String authorizationId) {
        return answer(ledger.voidAuthorization(key, authorizationId));
    }

    @Override
    public PspResponse lookup(String key) {
        return ledger.lookup(key).map(view -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = (Map<String, Object>) view.get("body");
            return classify((Integer) view.get("httpStatus"), body);
        }).orElse(new PspResponse.NeverSeen());
    }

    private static PspResponse answer(PspLedger.Result r) {
        if (r.delayMs() > 0) {
            return new PspResponse.Unknown("timeout (the provider acted)");
        }
        return classify(r.status(), r.body());
    }

    /** Same rules as the HTTP adapter. */
    private static PspResponse classify(int status, Map<String, Object> body) {
        if (status == 200 || status == 201) {
            Object amount = body.get("amount");
            return new PspResponse.Succeeded((String) body.get("authorizationId"), amount == null ? null : new BigDecimal((String) amount));
        }
        if (status == 402) {
            return new PspResponse.Declined(String.valueOf(body.get("code")));
        }
        if (status == 503) {
            return new PspResponse.NotExecuted("503");
        }
        if (status >= 500) {
            return new PspResponse.Unknown("HTTP " + status);
        }
        return new PspResponse.Rejected(String.valueOf(body.get("error")));
    }
}
