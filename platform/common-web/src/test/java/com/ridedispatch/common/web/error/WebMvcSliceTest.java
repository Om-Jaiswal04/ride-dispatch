package com.ridedispatch.common.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Services' {@code @WebMvcTest} slices must see the same error contract as production. */
@WebMvcTest(controllers = ErrorScenariosController.class)
class WebMvcSliceTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void sliceTestsGetTheGlobalExceptionHandler() {
        assertThat(mvc.get().uri("/test/conflict").exchange()).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("TRIP_ALREADY_ACTIVE");
    }
}
