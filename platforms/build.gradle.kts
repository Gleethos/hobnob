// Hobnob in a single jar: Hobnob, Iroh, and JNA, with which Iroh calls its native library, but of the native libraries only those that
// the app needs. They are nearly all that is large, so an app that runs on one platform saves most of it.
//
//   ./gradlew platformJars              all of these jars, into platforms/build/libs
//   ./gradlew :platforms:linuxX64       only one, for one platform
//   ./gradlew :platforms:linux          one for Linux on both processors
//   ./gradlew :platforms:allPlatforms   one that works everywhere
plugins {
    base
}

description = "Hobnob in a single jar, for one platform or for several."

repositories {
    mavenCentral()
}

/// @param natives the directories of the platforms' libraries, in Iroh's jar and in JNA's
class Platform(val task: String, val classifier: String, vararg val natives: String)

val single = listOf(
    Platform("linuxX64", "linux-x64", "linux-x86-64"),
    Platform("linuxArm64", "linux-arm64", "linux-aarch64"),
    Platform("windowsX64", "windows-x64", "win32-x86-64"),
    Platform("macosArm64", "macos-arm64", "darwin-aarch64"),
)
val platforms = single + listOf(
    Platform("linux", "linux", "linux-x86-64", "linux-aarch64"),
    Platform("allPlatforms", "all-platforms", *single.flatMap { it.natives.toList() }.toTypedArray()),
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
        from(rootProject.file("LICENSE")) { into("META-INF/licenses/hobnob") }
        from("NOTICE") { into("META-INF") }
        from({ packed.map { zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF")
            val libraries = Regex("""(com/sun/jna/)?([^/]+)/[^/]+\.(so|dll|dylib|jnilib|a)""")
            exclude { file -> libraries.matchEntire(file.path)?.let { it.groupValues[2] !in platform.natives } ?: false }
        }
        includeEmptyDirs = false
        // Two files with the same name would mean that one of the libraries is not what this expects.
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }
}

tasks.register("platformJars") {
    group = "build"
    description = "Packs Hobnob into a jar for each platform, one for Linux, and one for all platforms."
    dependsOn(jars)
}
tasks.assemble { dependsOn(jars) }
