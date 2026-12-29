package com.ridedispatch.payment.adapter.in.web;

import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.payment.application.PaymentErrorCode;
import com.ridedispatch.payment.application.PaymentQueries;
import com.ridedispatch.payment.domain.Payment;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PaymentController {

    record PaymentResponse(UUID tripId, String status, String currency, String authorized, @Nullable String captured,
            @Nullable String shortfall, @Nullable String failureReason, boolean settling) {

        static PaymentResponse of(Payment p) {
            return new PaymentResponse(p.tripId(), p.status().name(), p.currency().getCurrencyCode(), p.authAmount().toPlainString(),
                    p.capturedAmount() == null ? null : p.capturedAmount().toPlainString(),
                    p.shortfall() == null ? null : p.shortfall().toPlainString(), p.failureReason(), p.nextAttemptAt() != null);
        }
    }

    private final PaymentQueries payments;

    PaymentController(PaymentQueries payments) {
        this.payments = payments;
    }

    /** The rider's own trip payment (others' are "not found"); operators may read any. */
    @GetMapping("/api/v1/payments/{tripId}")
    @PreAuthorize("hasAnyRole('RIDER', 'OPERATOR')")
    PaymentResponse payment(@PathVariable UUID tripId, AuthenticatedUser caller) {
        Payment payment = payments.find(tripId)
                .filter(p -> caller.hasRole(Role.OPERATOR) || p.riderId().equals(caller.id()))
                .orElseThrow(() -> new ApiException(PaymentErrorCode.PAYMENT_NOT_FOUND, "No payment for this ride."));
        return PaymentResponse.of(payment);
    }
}
