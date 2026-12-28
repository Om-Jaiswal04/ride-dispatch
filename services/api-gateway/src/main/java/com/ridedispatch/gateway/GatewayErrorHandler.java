package com.ridedispatch.gateway;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Failures raised <em>by the gateway</em> (no route, downstream unreachable or too slow) become Problem Details, like
 * every error from the services. Error responses that services return are passed through untouched.
 * Ordered before Boot's default handler.
 */
@Component
@Order(-2)
class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final ProblemResponses problems;

    GatewayErrorHandler(ProblemResponses problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        HttpStatus status = statusFor(ex);
        String path = exchange.getRequest().getPath().value();
        if (status.is5xxServerError()) {
            log.warn("Gateway error {} for {} {}: {}", status.value(), exchange.getRequest().getMethod(), path, ex.toString());
        }
        return problems.write(exchange, status, detailFor(status));
    }

    static HttpStatus statusFor(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ResponseStatusException rse) {
                HttpStatus resolved = HttpStatus.resolve(rse.getStatusCode().value());
                return resolved == null ? HttpStatus.INTERNAL_SERVER_ERROR : resolved;
            }
            if (t instanceof ConnectException || isPoolExhaustion(t)) {
                return HttpStatus.SERVICE_UNAVAILABLE;
            }
            if (t instanceof TimeoutException) {
                return HttpStatus.GATEWAY_TIMEOUT;
            }
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    /**
     * Reactor Netty's connection pool rejects acquisitions when the bulkhead is full (timeout or pending limit). Its
     * exception types live in a shaded package, so they are matched by name rather than imported.
     */
    private static boolean isPoolExhaustion(Throwable t) {
        String name = t.getClass().getSimpleName();
        return name.equals("PoolAcquireTimeoutException") || name.equals("PoolAcquirePendingLimitException");
    }

    private static String detailFor(HttpStatus status) {
        return switch (status) {
            case NOT_FOUND -> "No API route matches this path.";
            case SERVICE_UNAVAILABLE -> "The service handling this request is unavailable. Retry later.";
            case GATEWAY_TIMEOUT -> "The service handling this request did not respond in time.";
            default -> status.is5xxServerError() ? "An unexpected error occurred." : status.getReasonPhrase();
        };
    }
}
