plugins {
    id("rd.spring-boot-service")
}

description = "Load/demo generator: thousands of simulated drivers using only the public APIs."

dependencies {
    implementation(project(":platform:common-domain"))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation(libs.jackson.databind)
}
