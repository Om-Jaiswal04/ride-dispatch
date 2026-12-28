plugins {
    id("rd.java-library")
}

description = "Framework-free value objects shared across services (no Spring, no persistence)."

dependencies {
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.jqwik)
}
