plugins {
    id("rd.java-library")
}

description = "Transactional outbox (ADR-0005): write events in the business transaction, relay them to Kafka in order."

dependencies {
    api(project(":platform:common-events"))
    api(project(":platform:common-observability"))
    api(libs.spring.boot.starter.jdbc)
    api(libs.spring.boot.starter.kafka)
    implementation(libs.micrometer.core)
    implementation(libs.jackson.databind)
}
