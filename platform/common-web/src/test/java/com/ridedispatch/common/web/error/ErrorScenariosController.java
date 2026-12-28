package com.ridedispatch.common.web.error;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/test")
class ErrorScenariosController {

    enum TestErrorCode implements ErrorCode {
        TRIP_ALREADY_ACTIVE(HttpStatus.CONFLICT, "Trip already active"),
        UPSTREAM_BROKEN(HttpStatus.BAD_GATEWAY, "Upstream failure");

        private final HttpStatus status;
        private final String title;

        TestErrorCode(HttpStatus status, String title) {
            this.status = status;
            this.title = title;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public HttpStatus status() {
            return status;
        }

        @Override
        public String title() {
            return title;
        }
    }

    record CreateRideRequest(
            @NotBlank String quoteId,
            @DecimalMin("-90") @DecimalMax("90") double lat,
            @DecimalMin("-180") @DecimalMax("180") double lng) {
    }

    @GetMapping("/conflict")
    String conflict() {
        throw new ApiException(TestErrorCode.TRIP_ALREADY_ACTIVE, "Rider already has an active trip.",
                Map.of("activeTripId", "trip-123"));
    }

    @GetMapping("/bad-gateway")
    String badGateway() {
        throw new ApiException(TestErrorCode.UPSTREAM_BROKEN, "Pricing is unavailable.");
    }

    @PostMapping("/rides")
    String createRide(@Valid @RequestBody CreateRideRequest request) {
        return "ok:" + request.quoteId();
    }

    @GetMapping("/rides")
    String listRides(@RequestParam @Min(1) @Max(100) int limit) {
        return "ok:" + limit;
    }

    @GetMapping("/boom")
    String boom() {
        throw new IllegalStateException("password=hunter2 host=db-primary.internal");
    }

    @GetMapping("/traced")
    String traced() {
        // Simulates Micrometer Tracing, which keeps the trace id in the MDC for the whole request.
        MDC.put(GlobalExceptionHandler.MDC_TRACE_ID, "4bf92f3577b34da6a3ce929d0e0e4736");
        throw new ApiException(CommonErrorCode.NOT_FOUND, "Trip not found.");
    }

    @GetMapping("/denied")
    String denied() {
        throw new AccessDeniedException("not your trip");
    }
}
