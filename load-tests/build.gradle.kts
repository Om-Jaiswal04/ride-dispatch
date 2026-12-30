// Gatling load tests (Phase 8). Deliberately NOT on the shared Java conventions: those import the Spring Boot BOM,
// which would force Spring's Netty/Jackson versions onto Gatling. Gatling runs as a plain library through
// io.gatling.app.Gatling (no Gradle plugin: the official one is not tested against Gradle 9).
//
//   ./gradlew :load-tests:gatlingRun -Psimulation=DriverPingSimulation -Pdrivers=2000 -Pduration=300
//
// Every -P<name>=<value> is passed to the simulation as the system property rd.<name>.
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.versions.java.get())
    }
}

dependencies {
    implementation(libs.gatling.charts.highcharts)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial", "-Werror"))
}

val simulationParameters = listOf("drivers", "riders", "rate", "ramp", "duration", "pace", "cancelAfter", "firstIndex", "baseUrl", "wsUrl")

tasks.register<JavaExec>("gatlingRun") {
    group = "verification"
    description = "Runs one Gatling simulation (-Psimulation=<class simple name>) against a running local system."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "io.gatling.app.Gatling"
    val simulation = providers.gradleProperty("simulation").orElse("DriverPingSimulation")
    val results = layout.buildDirectory.dir("reports/gatling")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("-s", "com.ridedispatch.loadtests." + simulation.get(), "-rf", results.get().asFile.absolutePath)
    })
    simulationParameters.forEach { name ->
        providers.gradleProperty(name).orNull?.let { systemProperty("rd.$name", it) }
    }
    jvmArgs("-Xms1g", "-Xmx4g", "-XX:+HeapDumpOnOutOfMemoryError", "-XX:MaxInlineLevel=20", "-XX:MaxTrivialSize=12",
        // Gatling encodes its stats log through String internals (io.gatling.core.stats.writer.StringInternals).
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED")
    outputs.upToDateWhen { false }
}
