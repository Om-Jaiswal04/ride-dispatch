// Deployable Spring Boot services under services/.
plugins {
    id("rd.java-conventions")
    id("org.springframework.boot")
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun lib(alias: String) = libs.findLibrary(alias).orElseThrow { IllegalArgumentException("No catalog entry '$alias'") }

dependencies {
    // Generates metadata for @ConfigurationProperties (IDE completion + validation of application.yml keys).
    "annotationProcessor"(lib("spring-boot-configuration-processor"))
}

springBoot {
    // Exposes build version/time at /actuator/info. Time excluded so the task stays cacheable/reproducible.
    buildInfo {
        excludes = setOf("time")
    }
}

// Only the executable boot jar is a deliverable; the plain jar would just be confusing.
tasks.named<Jar>("jar") {
    enabled = false
}
