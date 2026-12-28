package com.ridedispatch.common.web.error;

import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.ClassUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every exception raised by a controller into an RFC 9457 Problem Details response
 * ({@code application/problem+json}) with these members on top of type/title/status/detail:
 *
 * <ul>
 *   <li>{@code code} — stable machine-readable {@link ErrorCode}, always present;</li>
 *   <li>{@code instance} — the request path that failed (standard member, filled in when absent);</li>
 *   <li>{@code traceId} — the current distributed-trace id (from the logging MDC), when tracing is active;</li>
 *   <li>{@code errors} — list of {@link FieldViolation} for validation failures.</li>
 * </ul>
 *
 * Unexpected exceptions become a generic 500 — their message is logged, never returned, because it may contain
 * SQL, hostnames or other internals. Registered by {@code CommonWebAutoConfiguration}; deliberately not
 * picked up by component scanning of service packages.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    public static final String CODE = "code";
    public static final String TRACE_ID = "traceId";
    public static final String ERRORS = "errors";

    /** MDC key populated by Micrometer Tracing. */
    static final String MDC_TRACE_ID = "traceId";

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static final boolean SECURITY_PRESENT = ClassUtils.isPresent(
            "org.springframework.security.access.AccessDeniedException", GlobalExceptionHandler.class.getClassLoader());

    private static final Comparator<FieldViolation> BY_FIELD =
            Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message);

    @ExceptionHandler(ApiException.class)
    public @Nullable ResponseEntity<Object> handleApiException(ApiException ex, WebRequest request) {
        ErrorCode errorCode = ex.errorCode();
        ProblemDetail body = problem(errorCode, ex.getMessage());
        ex.properties().forEach(body::setProperty);
        if (errorCode.status().is5xxServerError()) {
            log.error("Request failed with {}", errorCode.code(), ex);
        } else {
            log.debug("Request rejected with {}: {}", errorCode.code(), ex.getMessage());
        }
        return respond(ex, body, request);
    }

    /** Raised by {@code @Validated} beans (AOP method validation), e.g. in the application layer. */
    @ExceptionHandler(ConstraintViolationException.class)
    public @Nullable ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
        List<FieldViolation> violations = ex.getConstraintViolations().stream()
                .map(v -> new FieldViolation(v.getPropertyPath().toString(), v.getMessage()))
                .sorted(BY_FIELD)
                .toList();
        return respond(ex, validationProblem(violations), request);
    }

    /** Last resort: anything unhandled is an internal error. */
    @ExceptionHandler(Exception.class)
    public @Nullable ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) throws Exception {
        if (SECURITY_PRESENT && SecurityExceptions.isSecurityException(ex)) {
            // Re-throwing lets Spring Security's ExceptionTranslationFilter produce the proper 401/403.
            throw ex;
        }
        log.error("Unhandled exception", ex);
        return respond(ex, problem(CommonErrorCode.INTERNAL_ERROR, "An unexpected error occurred."), request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, validationProblem(violationsOf(ex.getBindingResult())), headers, status, request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldViolation> violations = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            if (result instanceof ParameterErrors errors) {
                violations.addAll(violationsOf(errors));
            } else {
                String name = Objects.requireNonNullElse(result.getMethodParameter().getParameterName(), "parameter");
                for (MessageSourceResolvable error : result.getResolvableErrors()) {
                    violations.add(new FieldViolation(name, messageOf(error)));
                }
            }
        }
        for (MessageSourceResolvable error : ex.getCrossParameterValidationResults()) {
            violations.add(new FieldViolation("parameters", messageOf(error)));
        }
        violations.sort(BY_FIELD);
        return handleExceptionInternal(ex, validationProblem(violations), headers, status, request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // The parser message can echo request content and internal type names; keep it out of the response.
        log.debug("Unreadable request body: {}", ex.getMessage());
        ProblemDetail body = problem(CommonErrorCode.MALFORMED_REQUEST, "Request body is missing or not valid JSON.");
        return handleExceptionInternal(ex, body, headers, status, request);
    }

    /**
     * Single exit point for every response this advice produces, including those built by the
     * {@link ResponseEntityExceptionHandler} base class: guarantees {@code code} and {@code traceId} are present.
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            Object code = problem.getProperties() == null ? null : problem.getProperties().get(CODE);
            if (code == null) {
                problem.setProperty(CODE, defaultCodeFor(statusCode));
            }
            if (problem.getInstance() == null && request instanceof ServletWebRequest servletRequest) {
                URI instance = toUriOrNull(servletRequest.getRequest().getRequestURI());
                if (instance != null) {
                    problem.setInstance(instance);
                }
            }
            String traceId = MDC.get(MDC_TRACE_ID);
            if (traceId != null && !traceId.isBlank()) {
                problem.setProperty(TRACE_ID, traceId);
            }
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    /** Returns {@code null} only if the response was already committed (nothing more can be written). */
    private @Nullable ResponseEntity<Object> respond(Exception ex, ProblemDetail body, WebRequest request) {
        return handleExceptionInternal(ex, body, new HttpHeaders(), HttpStatusCode.valueOf(body.getStatus()), request);
    }

    /** An error response must never fail because of an odd request path; omit {@code instance} instead. */
    static @Nullable URI toUriOrNull(String path) {
        try {
            return new URI(path);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static ProblemDetail problem(ErrorCode errorCode, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(errorCode.status(), detail);
        body.setTitle(errorCode.title());
        body.setProperty(CODE, errorCode.code());
        return body;
    }

    private static ProblemDetail validationProblem(List<FieldViolation> violations) {
        ProblemDetail body = problem(CommonErrorCode.VALIDATION_FAILED, "Request validation failed.");
        body.setProperty(ERRORS, violations);
        return body;
    }

    private static List<FieldViolation> violationsOf(Errors errors) {
        List<FieldViolation> violations = new ArrayList<>();
        for (FieldError error : errors.getFieldErrors()) {
            violations.add(new FieldViolation(error.getField(), messageOf(error)));
        }
        for (ObjectError error : errors.getGlobalErrors()) {
            violations.add(new FieldViolation(error.getObjectName(), messageOf(error)));
        }
        violations.sort(BY_FIELD);
        return violations;
    }

    private static String messageOf(MessageSourceResolvable error) {
        return Objects.requireNonNullElse(error.getDefaultMessage(), "is invalid");
    }

    private static String defaultCodeFor(HttpStatusCode status) {
        for (CommonErrorCode candidate : CommonErrorCode.values()) {
            // VALIDATION_FAILED is only set explicitly; a bare 400 from the framework means the request was malformed.
            if (candidate.status().value() == status.value() && candidate != CommonErrorCode.VALIDATION_FAILED) {
                return candidate.code();
            }
        }
        return status.is5xxServerError() ? CommonErrorCode.INTERNAL_ERROR.code() : "HTTP_" + status.value();
    }

    /** Isolated so Spring Security classes are only loaded when Spring Security is on the classpath. */
    private static final class SecurityExceptions {

        static boolean isSecurityException(Throwable ex) {
            return ex instanceof org.springframework.security.access.AccessDeniedException
                    || ex instanceof org.springframework.security.core.AuthenticationException;
        }
    }
}
