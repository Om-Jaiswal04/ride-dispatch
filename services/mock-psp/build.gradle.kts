plugins {
    id("rd.java-library")
    application
}

description = "Mock payment provider: an idempotent card-auth ledger over HTTP with fault injection (no framework)."

application {
    mainClass = "com.ridedispatch.mockpsp.MockPspMain"
}

dependencies {
    implementation(libs.jackson.databind)
}
