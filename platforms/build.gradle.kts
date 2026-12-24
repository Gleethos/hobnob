// Hobnob for one platform each, in a single jar: Hobnob, Iroh, and JNA, with which Iroh calls its native library, but of the native
// libraries only those for this platform. They are nearly all that is large, so an app that runs on one platform saves most of it.
//
//   ./gradlew platformJars          all of them, into platforms/build/libs
//   ./gradlew :platforms:linuxX64   only one
plugins {
    base
}

description = "One slim jar for each platform."

repositories {
    mavenCentral()
}

/// @param task   what the task and the jar are called
/// @param native the directory of the platform's library, in Iroh's jar and in JNA's
class Platform(val task: String, val classifier: String, val native: String)

val platforms = listOf(
    Platform("linuxX64", "linux-x64", "linux-x86-64"),
    Platform("linuxArm64", "linux-arm64", "linux-aarch64"),
    Platform("windowsX64", "windows-x64", "win32-x86-64"),
    Platform("macosArm64", "macos-arm64", "darwin-aarch64"),
)

// Only what goes into the jar. An app has these two libraries' own dependencies as ordinary ones: see the README.
val packed = configurations.create("packed") { isTransitive = false }
dependencies {
    packed(project(":api"))
    packed(project(":core"))
    packed("computer.iroh:iroh:1.2.0")
    packed("net.java.dev.jna:jna:5.15.0")
}

val jars = platforms.map { platform ->
    tasks.register<Jar>(platform.task) {
        group = "build"
        description = "Packs Hobnob for ${platform.classifier} into one jar."
        destinationDirectory = layout.buildDirectory.dir("libs")
        archiveBaseName = "hobnob"
        archiveClassifier = platform.classifier
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        dependsOn(packed)
        from({ packed.map { zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF")
            val libraries = Regex("""(com/sun/jna/)?([^/]+)/[^/]+\.(so|dll|dylib|jnilib|a)""")
            exclude { file -> libraries.matchEntire(file.path)?.let { it.groupValues[2] != platform.native } ?: false }
        }
        includeEmptyDirs = false
        // Two files with the same name would mean that one of the libraries is not what this expects.
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }
}

tasks.register("platformJars") {
    group = "build"
    description = "Packs Hobnob for each platform into a jar of its own."
    dependsOn(jars)
}
tasks.assemble { dependsOn(jars) }
