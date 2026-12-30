plugins {
    id("rd.java-library")
}

description = "Tracing (OpenTelemetry via Micrometer), log export and shared observability defaults for every service."

dependencies {
    api(libs.spring.boot.starter.opentelemetry)
    api(libs.micrometer.tracing)
    implementation(libs.otel.logback.appender)
    compileOnly(libs.spring.boot.starter.actuator)
    compileOnly(libs.spring.boot.starter.kafka)
    compileOnly(libs.jackson.databind)
    implementation(project(":platform:common-events"))

    testImplementation(libs.spring.boot.starter.test)
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testImplementation("io.micrometer:micrometer-tracing-bridge-otel")
}
