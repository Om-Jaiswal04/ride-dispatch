// Baseline for every JVM module: Java 25 toolchain, strict compiler, JUnit Platform, JaCoCo.
plugins {
    java
    jacoco
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun lib(alias: String) = libs.findLibrary(alias).orElseThrow { IllegalArgumentException("No catalog entry '$alias'") }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.findVersion("java").get().requiredVersion)
    }
}

dependencies {
    // Spring Boot BOM as a native Gradle platform: aligns versions of every Spring-managed library.
    "implementation"(platform(lib("spring-boot-bom")))
    "compileOnly"(platform(lib("spring-boot-bom")))
    "annotationProcessor"(platform(lib("spring-boot-bom")))
    "testImplementation"(platform(lib("spring-boot-bom")))

    "compileOnly"(lib("jspecify"))
    "testCompileOnly"(lib("jspecify"))

    "testImplementation"(lib("junit-jupiter"))
    "testImplementation"(lib("assertj-core"))
    "testRuntimeOnly"(lib("junit-platform-launcher"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // -parameters: Spring relies on real parameter names. -Werror: warnings are bugs waiting to happen.
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial", "-Werror"))
}

// Load Mockito's inline mock maker as a -javaagent instead of letting it self-attach at runtime:
// JDK 21+ warns about dynamic agent loading and a future JDK will disallow it (JEP 451).
// (Transitive so the BOM constraint applies; only the mockito-core jar is passed as the agent.)
val mockitoAgentDeps = configurations.dependencyScope("mockitoAgentDeps")
val mockitoAgent = configurations.resolvable("mockitoAgent") {
    extendsFrom(mockitoAgentDeps.get())
}

dependencies {
    "mockitoAgentDeps"(platform(lib("spring-boot-bom")))
    "mockitoAgentDeps"(lib("mockito-core"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // JEP 472: Testcontainers' JNA loads native code; grant it explicitly instead of printing warnings.
    // (The remaining "Sharing is only supported for boot loader classes" JVM notice is benign: Mockito appends
    // to the boot class path, which only limits class-data sharing for that test JVM.)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    val agentFiles: FileCollection = files(mockitoAgent)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        agentFiles.files.filter { it.name.startsWith("mockito-core") }.map { "-javaagent:${it.absolutePath}" }
    })
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
    finalizedBy(tasks.named("jacocoTestReport"))
}

jacoco {
    toolVersion = libs.findVersion("jacoco").get().requiredVersion
}

tasks.named<JacocoReport>("jacocoTestReport") {
    reports {
        xml.required = true
        html.required = true
    }
}
