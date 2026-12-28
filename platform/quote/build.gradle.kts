plugins {
    id("rd.java-library")
}

description = "Signed fare quotes: issued by pricing-service, verified by trip-service without calling it (ADR-0012)."

dependencies {
    api(project(":platform:common-domain"))
    implementation(libs.jackson.databind)

    testImplementation(libs.jqwik)
}
