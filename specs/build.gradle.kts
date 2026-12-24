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

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
