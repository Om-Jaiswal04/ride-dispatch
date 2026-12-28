package com.ridedispatch.common.web.error;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Throw from any layer to produce a Problem Details response with the given {@link ErrorCode}. The {@code detail}
 * message is returned to the client, so it must never contain secrets or internal identifiers.
 */
public class ApiException extends RuntimeException {

    /** Members defined by RFC 9457 or by our error contract; extra properties may not overwrite them. */
    static final Set<String> RESERVED_PROPERTIES =
            Set.of("type", "title", "status", "detail", "instance", "code", "traceId", "errors");

    private final ErrorCode errorCode;
    private final Map<String, Object> properties;

    public ApiException(ErrorCode errorCode, String detail) {
        this(errorCode, detail, Map.of(), null);
    }

    /** @param properties extra Problem Details members, e.g. {@code Map.of("activeTripId", id)} */
    public ApiException(ErrorCode errorCode, String detail, Map<String, Object> properties) {
        this(errorCode, detail, properties, null);
    }

    public ApiException(ErrorCode errorCode, String detail, Map<String, Object> properties, @Nullable Throwable cause) {
        super(Objects.requireNonNull(detail, "detail"), cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        for (String key : properties.keySet()) {
            if (RESERVED_PROPERTIES.contains(key)) {
                throw new IllegalArgumentException("'" + key + "' is a reserved Problem Details member");
            }
        }
        this.properties = Map.copyOf(properties);
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public Map<String, Object> properties() {
        return properties;
    }

    @Override
    public String getMessage() {
        return Objects.requireNonNull(super.getMessage());
    }
}
