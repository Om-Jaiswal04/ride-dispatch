package com.ridedispatch.common.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Boots the real auto-configuration (via the AutoConfiguration.imports file) and checks the error contract. */
@SpringBootTest(classes = TestApplication.class, properties = "spring.mvc.problemdetails.enabled=true")
@AutoConfigureMockMvc
class GlobalExceptionHandlerIntegrationTest {

    private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private ApplicationContext context;

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void ourHandlerIsTheOnlyExceptionHandlerEvenWithBootProblemDetailsEnabled() {
        assertThat(context.getBeansOfType(ResponseEntityExceptionHandler.class))
                .hasSize(1)
                .allSatisfy((name, bean) -> assertThat(bean).isExactlyInstanceOf(GlobalExceptionHandler.class));
    }

    @Test
    void apiExceptionMapsToProblemDetailWithCodeAndExtraProperties() {
        MvcTestResult result = mvc.get().uri("/test/conflict").exchange();

        assertThat(result).hasStatus(409).hasContentTypeCompatibleWith(PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("TRIP_ALREADY_ACTIVE");
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Trip already active");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Rider already has an active trip.");
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(409);
        assertThat(result).bodyJson().extractingPath("$.instance").isEqualTo("/test/conflict");
        assertThat(result).bodyJson().extractingPath("$.activeTripId").isEqualTo("trip-123");
        assertThat(result).bodyJson().doesNotHavePath("$.traceId");
    }

    @Test
    void serverSideApiExceptionKeepsItsStatus() {
        MvcTestResult result = mvc.get().uri("/test/bad-gateway").exchange();

        assertThat(result).hasStatus(502);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("UPSTREAM_BROKEN");
    }

    @Test
    void invalidRequestBodyListsEveryFieldViolation() {
        MvcTestResult result = mvc.post().uri("/test/rides")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quoteId\":\" \",\"lat\":91,\"lng\":-181}")
                .exchange();

        assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[*].field").asArray()
                .containsExactly("lat", "lng", "quoteId");
        assertThat(result).bodyJson().extractingPath("$.errors[0].message").asString().contains("90");
    }

    @Test
    void validRequestBodyPasses() {
        MvcTestResult result = mvc.post().uri("/test/rides")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quoteId\":\"q-1\",\"lat\":12.9,\"lng\":77.5}")
                .exchange();

        assertThat(result).hasStatusOk().hasBodyTextEqualTo("ok:q-1");
    }

    @Test
    void invalidRequestParameterIsAValidationFailure() {
        MvcTestResult result = mvc.get().uri("/test/rides?limit=0").exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("limit");
    }

    @Test
    void malformedJsonIsRejectedWithoutEchoingParserInternals() {
        MvcTestResult result = mvc.post().uri("/test/rides")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quoteId\": ")
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("MALFORMED_REQUEST");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Request body is missing or not valid JSON.");
    }

    @Test
    void frameworkErrorsGetStableCodes() {
        assertThat(mvc.get().uri("/test/no-such-route").exchange()).hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
        assertThat(mvc.delete().uri("/test/conflict").exchange()).hasStatus(405)
                .bodyJson().extractingPath("$.code").isEqualTo("METHOD_NOT_ALLOWED");
        assertThat(mvc.post().uri("/test/rides").contentType(MediaType.TEXT_PLAIN).content("x").exchange())
                .hasStatus(415).bodyJson().extractingPath("$.code").isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(mvc.get().uri("/test/rides").exchange()).hasStatus(400)
                .bodyJson().extractingPath("$.code").isEqualTo("MALFORMED_REQUEST");
    }

    @Test
    void unexpectedExceptionsBecomeGeneric500sThatLeakNothing() {
        MvcTestResult result = mvc.get().uri("/test/boom").exchange();

        assertThat(result).hasStatus(500);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("INTERNAL_ERROR");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("An unexpected error occurred.");
        assertThat(result).body().asString().doesNotContain("hunter2").doesNotContain("db-primary");
    }

    @Test
    void includesTraceIdWhenTracingIsActive() {
        MvcTestResult result = mvc.get().uri("/test/traced").exchange();

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.traceId").isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }

    @Test
    void securityExceptionsPropagateToSpringSecurityInsteadOfBecoming500() {
        // Propagates out of the DispatcherServlet (wrapped in ServletException), which is what lets
        // Spring Security's ExceptionTranslationFilter turn it into a 403.
        assertThat(mvc.get().uri("/test/denied")).hasFailed()
                .failure().isInstanceOf(ServletException.class)
                .cause().isInstanceOf(AccessDeniedException.class).hasMessage("not your trip");
    }
}
