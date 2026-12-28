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

// `./gradlew bootRun` targets local development: the 'local' profile (ephemeral keys, localhost infra) unless
// SPRING_PROFILES_ACTIVE says otherwise.
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    val profiles = providers.environmentVariable("SPRING_PROFILES_ACTIVE").orElse("local")
    systemProperty("spring.profiles.active", profiles.get())
}

// Only the executable boot jar is a deliverable; the plain jar would just be confusing.
tasks.named<Jar>("jar") {
    enabled = false
}
