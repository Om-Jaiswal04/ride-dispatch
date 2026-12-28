plugins {
    id("rd.java-library")
}

description = "Servlet-stack web conventions: RFC 9457 Problem Details error handling and error codes."

dependencies {
    api(libs.spring.boot.starter.webmvc)
    api(libs.spring.boot.starter.validation)
    implementation(libs.micrometer.core)
    // Optional: only used to let security exceptions propagate to Spring Security's filters when present.
    compileOnly(libs.spring.security.core)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.security.core)
}
