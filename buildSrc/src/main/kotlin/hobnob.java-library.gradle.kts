// What every Java module of Hobnob's has in common: the Java version and the static checks.
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    `java-library`
    `maven-publish`
    id("net.ltgt.errorprone")
}

group = "dev.hobnob"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(27)
    }
    withSourcesJar()
}

base {
    archivesName = "hobnob-${project.name}"
}

dependencies {
    errorprone("com.uber.nullaway:nullaway:0.14.4")
    errorprone("com.google.errorprone:error_prone_core:2.53.0")
    api("org.jspecify:jspecify:1.0.0")
}

tasks.withType<JavaCompile>().configureEach {
    // Java 25, the newest version with long-term support.
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("--should-stop=ifError=FLOW", "-Xlint:all,-serial,-processing", "-Werror"))
    options.errorprone {
        // Null safety: every package is @NullMarked, so a type without @Nullable is never null.
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:OnlyNullMarked", "true")
        check("EqualsIncompatibleType", CheckSeverity.ERROR)
        // InvalidBlockTag: a record says in `@throws` what its constructor refuses.
        disable("StringConcatToTextBlock", "InvalidBlockTag")
    }
}

// The same jar for the same sources, so that a project that keeps a copy can tell whether it is up to date.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

publishing {
    publications.create<MavenPublication>("library") {
        artifactId = "hobnob-${project.name}"
        from(components["java"])
    }
}
