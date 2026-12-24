import java.util.Properties

// Hobnob's scenarios, in a module of their own, so that they can use public types only, as an app
// does. They are written in Groovy with Spock.
plugins {
    groovy
    jacoco
}

description = "The scenarios: what Hobnob does, as documentation that runs."

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(27)
    }
}

dependencies {
    testImplementation(project(":core"))

    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:6.0.3")
    testImplementation("org.apache.groovy:groovy:5.0.6")
    testImplementation("org.spockframework:spock-core:2.4-groovy-5.0")

    // Gives specifications `reportInfo`, and renders them into build/spock-reports. It is built
    // against Groovy 4 and Spock 2.3; this project's own versions are used instead.
    testImplementation("com.athaydes:spock-reports:2.5.1-groovy-4.0") {
        exclude(group = "org.codehaus.groovy")
        exclude(group = "org.apache.groovy")
        exclude(group = "org.spockframework")
    }
    testImplementation("org.apache.groovy:groovy-templates:5.0.6")
    testImplementation("org.apache.groovy:groovy-json:5.0.6")

    // Used by The_Shape_Of_The_Code_Spec.
    testImplementation("com.tngtech.archunit:archunit:1.5.1")
}

// The program for the slow way: Tor, as the Tor Project bundles it, for the scenarios that start it.
val torPins = Properties().apply { rootProject.file("gradle/tor-bundles.properties").inputStream().use { load(it) } }
val processor = if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "aarch64" else "x86_64"
val slowWayProgram = tasks.register<FetchTor>("slowWayProgram") {
    description = "Downloads and verifies the program for the slow way, for Linux."
    url = torPins.getProperty(processor)
    sha256 = torPins.getProperty("$processor.sha256")
    // Not in `build`, so that `clean` does not make the next build download it again.
    directory = rootProject.layout.projectDirectory.dir(".gradle/slow-way")
    onlyIf { System.getProperty("os.name") == "Linux" }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    dependsOn(slowWayProgram)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("hobnob.slowWayProgram", rootProject.file(".gradle/slow-way/tor/tor").path)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Most scenarios wait for something, and none shares anything with another specification.
tasks.test { maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 6) }

// ./gradlew internetTest: the scenarios that need the real internet, or a lot of patience.
val internetTest = tasks.register<Test>("internetTest") {
    description = "Runs the scenarios that connect over the real internet, on both ways. Takes a few minutes."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("hobnob.internet", "true")
    filter { includeTestsMatching("*Over_The_Internet_Spec") }
    outputs.upToDateWhen { false }
}

// The scenarios in which two devices connect, with the slim jar for this platform in place of the libraries that are in it.
val platformJar = when (System.getProperty("os.name") to processor) {
    ("Linux" to "x86_64") -> "linuxX64"
    ("Linux" to "aarch64") -> "linuxArm64"
    else -> null
}
if (platformJar != null) {
    val slim = project(":platforms").layout.buildDirectory.file("libs").map { it.asFile }
    val platformJarTest = tasks.register<Test>("platformJarTest") {
        description = "Connects two peers with nothing but the slim jar for this platform."
        group = "verification"
        dependsOn(":platforms:$platformJar")
        testClassesDirs = sourceSets.test.get().output.classesDirs
        val packed = Regex("(hobnob-api|hobnob-core|iroh|jna)-[0-9.]+\\.jar")
        val classifier = if (platformJar == "linuxX64") "linux-x64" else "linux-arm64"
        classpath = sourceSets.test.get().runtimeClasspath.filter { !packed.matches(it.name) && !it.path.matches(Regex(".*/(api|core)/build/classes/.*")) } +
            files(slim.map { it.resolve("hobnob-${project.version}-$classifier.jar") })
        filter { includeTestsMatching("*Connecting_Two_Devices_Spec") }
    }
    tasks.check { dependsOn(platformJarTest) }
}

// Coverage, opt-in: the scenarios are here, and what they test is in `api` and `core`.
jacoco { toolVersion = "0.8.16" }
tasks.withType<Test>().configureEach {
    val isMeasured = providers.gradleProperty("coverage").isPresent
    extensions.configure<JacocoTaskExtension> {
        isEnabled = isMeasured
        includes = listOf("dev.hobnob.*")
    }
}

// ./gradlew test coverage -Pcoverage, then open specs/build/reports/jacoco/coverage/html/index.html
tasks.register<JacocoReport>("coverage") {
    description = "How much of `api` and `core` the scenarios ran, as a report. Needs -Pcoverage."
    group = "verification"
    mustRunAfter(tasks.test, internetTest)
    executionData(fileTree(layout.buildDirectory.dir("jacoco")) { include("*.exec") })
    listOf(project(":api"), project(":core")).forEach { sourceSets(it.extensions.getByType<SourceSetContainer>()["main"]) }
    reports {
        html.required = true
        xml.required = true
        csv.required = true
    }
}
