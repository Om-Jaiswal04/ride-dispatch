package com.ridedispatch.common.web.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApiExceptionTest {

    @ParameterizedTest
    @ValueSource(strings = {"type", "title", "status", "detail", "instance", "code", "traceId", "errors"})
    void rejectsPropertiesThatWouldOverwriteContractMembers(String reserved) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ApiException(CommonErrorCode.CONFLICT, "x", Map.of(reserved, "v")))
                .withMessageContaining(reserved);
    }

    @Test
    void propertiesAreDefensivelyCopied() {
        Map<String, Object> props = new HashMap<>(Map.of("activeTripId", "t-1"));
        ApiException ex = new ApiException(CommonErrorCode.CONFLICT, "x", props);
        props.put("later", "mutation");
        assertThat(ex.properties()).containsOnlyKeys("activeTripId");
    }

    @Test
    void exposesCodeAndDetail() {
        ApiException ex = new ApiException(CommonErrorCode.NOT_FOUND, "Trip not found.");
        assertThat(ex.errorCode()).isEqualTo(CommonErrorCode.NOT_FOUND);
        assertThat(ex.getMessage()).isEqualTo("Trip not found.");
    }

    @Test
    void invalidRequestPathsDoNotBreakErrorRendering() {
        assertThat(GlobalExceptionHandler.toUriOrNull("/api/v1/rides/abc")).hasPath("/api/v1/rides/abc");
        assertThat(GlobalExceptionHandler.toUriOrNull("/bad path|x")).isNull();
    }
}
