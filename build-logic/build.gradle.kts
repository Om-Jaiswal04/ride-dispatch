plugins {
    `kotlin-dsl`
}

dependencies {
    // Makes the Spring Boot plugin available to the convention plugins (version from the catalog).
    implementation(libs.spring.boot.gradle.plugin)
}
