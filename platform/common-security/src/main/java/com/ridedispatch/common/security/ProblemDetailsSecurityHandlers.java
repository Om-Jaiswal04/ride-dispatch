package com.ridedispatch.common.security;

import com.ridedispatch.common.web.error.CommonErrorCode;
import com.ridedispatch.common.web.error.ErrorCode;
import com.ridedispatch.common.web.error.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * 401/403 responses in the same RFC 9457 format as every other error. Spring Security's bearer-token handlers
 * run first so the RFC 6750 {@code WWW-Authenticate} header is still set; only the body is added here.
 *
 * <p>The detail is deliberately generic: telling a client <em>why</em> its token failed (expired vs. bad
 * signature vs. wrong audience) helps attackers more than clients. The reason is in the header for debugging.
 */
final class ProblemDetailsSecurityHandlers {

    private final JsonMapper jsonMapper;
    private final BearerTokenAuthenticationEntryPoint bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
    private final BearerTokenAccessDeniedHandler bearerAccessDenied = new BearerTokenAccessDeniedHandler();

    ProblemDetailsSecurityHandlers(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    AuthenticationEntryPoint authenticationEntryPoint() {
        return (HttpServletRequest request, HttpServletResponse response, AuthenticationException ex) -> {
            bearerEntryPoint.commence(request, response, ex);
            write(request, response, CommonErrorCode.UNAUTHORIZED, "A valid bearer token is required.");
        };
    }

    AccessDeniedHandler accessDeniedHandler() {
        return (HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex) -> {
            bearerAccessDenied.handle(request, response, ex);
            write(request, response, CommonErrorCode.FORBIDDEN, "You are not allowed to perform this action.");
        };
    }

    private void write(HttpServletRequest request, HttpServletResponse response, ErrorCode code, String detail)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", code.title());
        body.put("status", code.status().value());
        body.put("detail", detail);
        body.put("instance", request.getRequestURI());
        body.put(GlobalExceptionHandler.CODE, code.code());
        String traceId = MDC.get("traceId");
        if (traceId != null && !traceId.isBlank()) {
            body.put(GlobalExceptionHandler.TRACE_ID, traceId);
        }
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
